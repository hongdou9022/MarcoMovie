import Foundation
import Network
import Security
import CryptoKit

/// The LAN peer gets a one-time challenge and the site origin, never a website session.
struct CloudTVLoginAddress: Sendable {
    let host: String
    let port: UInt16
    let fingerprint: String
    let nonce: String

    init(_ raw: String) throws {
        let pattern = #"^cloudtv://login\?host=([0-9.]{7,15})&port=([1-9][0-9]{0,4})&fp=([0-9a-f]{64})&nonce=([A-Za-z0-9_-]{43})$"#
        let range = NSRange(raw.startIndex..., in: raw)
        guard raw.utf8.count < 256,
              let match = try NSRegularExpression(pattern:pattern).firstMatch(in:raw,range:range),
              match.range == range else { throw CloudTVError.invalid }
        let input = raw as NSString
        let ip = input.substring(with:match.range(at:1))
        let octets = ip.components(separatedBy:".").compactMap { UInt8($0) }
        let value = input.substring(with:match.range(at:4))
        let base64 = value.replacingOccurrences(of:"-",with:"+").replacingOccurrences(of:"_",with:"/") + "="
        guard octets.count == 4, octets.map({ String($0) }).joined(separator:".") == ip,
              octets[0] == 10 || (octets[0] == 172 && (16...31).contains(octets[1])) ||
              (octets[0] == 192 && octets[1] == 168),
              let port = UInt16(input.substring(with:match.range(at:2))),
              let bytes = Data(base64Encoded:base64), bytes.count == 32, bytes.base64EncodedString() == base64
        else { throw CloudTVError.invalid }
        host = ip
        self.port = port
        fingerprint = input.substring(with:match.range(at:3))
        nonce = value
    }

    func frame(origin: String) throws -> Data {
        let payload = ["nonce":nonce, "server":origin]
        let packet: [String:Any] = ["v":1, "type":"login.start", "seq":"1", "payload":payload]
        let body = try JSONSerialization.data(withJSONObject:packet)
        guard (2...16_384).contains(body.count) else { throw CloudTVError.invalid }
        var count = UInt32(body.count).bigEndian
        return withUnsafeBytes(of:&count) { Data($0) } + body
    }

    static func ticket(_ body: Data, origin: String) throws -> String {
        guard (2...16_384).contains(body.count),
              let frame = try JSONSerialization.jsonObject(with:body) as? [String:Any],
              frame.count == 4, let version = frame["v"] as? NSNumber,
              CFGetTypeID(version) != CFBooleanGetTypeID(), version == 1,
              frame["type"] as? String == "login.ready", frame["seq"] as? String == "1",
              let payload = frame["payload"] as? [String:String], payload.count == 1, let qr = payload["qr"]
        else { throw CloudTVError.invalid }
        return try CloudTVAccount.televisionTicket(qr,origin:origin)
    }
}

/// All completion and cancellation paths are serialized on the connection queue.
final class CloudTVLoginExchange: @unchecked Sendable {
    private let queue = DispatchQueue(label:"com.cloud.movie.cloudtv.login")
    private var connection: NWConnection?
    private var result: CheckedContinuation<Data,Error>?
    private var cancelled = false

    private static func matches(_ trust: SecTrust, fingerprint: String) -> Bool {
        guard let leaf = SecTrustGetCertificateAtIndex(trust,0) else { return false }
        let digest = SHA256.hash(data:SecCertificateCopyData(leaf) as Data).map { String(format:"%02x",$0) }.joined()
        guard digest == fingerprint,
              SecTrustSetNetworkFetchAllowed(trust,false) == errSecSuccess,
              SecTrustSetPolicies(trust, SecPolicyCreateSSL(true,nil)) == errSecSuccess,
              SecTrustSetAnchorCertificates(trust,[leaf] as CFArray) == errSecSuccess,
              SecTrustSetAnchorCertificatesOnly(trust,true) == errSecSuccess else { return false }
        return SecTrustEvaluateWithError(trust,nil)
    }

    func read(_ address: CloudTVLoginAddress, origin: String) async throws -> String {
        let frame = try address.frame(origin:origin)
        guard let port = NWEndpoint.Port(rawValue:address.port) else { throw CloudTVError.invalid }
        let body: Data = try await withTaskCancellationHandler(operation: {
            try await withCheckedThrowingContinuation { continuation in
                queue.async {
                    guard !self.cancelled else { continuation.resume(throwing:CancellationError()); return }
                    self.result = continuation
                    let tls = NWProtocolTLS.Options()
                    sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions,.TLSv12)
                    sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { _, trust, complete in
                        let peer = sec_trust_copy_ref(trust).takeRetainedValue()
                        complete(Self.matches(peer, fingerprint:address.fingerprint))
                    }, self.queue)
                    let tcp = NWProtocolTCP.Options()
                    tcp.connectionTimeout = 5
                    let parameters = NWParameters(tls:tls,tcp:tcp)
                    parameters.prohibitedInterfaceTypes = [.cellular]
                    let link = NWConnection(host:NWEndpoint.Host(address.host),port:port,using:parameters)
                    self.connection = link
                    link.stateUpdateHandler = { [weak self] state in
                        guard let self else { return }
                        switch state {
                        case .failed, .cancelled: self.finish(.failure(CloudTVError.offline))
                        case .ready:
                            self.connection?.send(content:frame,completion:.contentProcessed { error in
                                if let error { self.finish(.failure(error)); return }
                                self.receive(4, header:true)
                            })
                        default: break
                        }
                    }
                    link.start(queue:self.queue)
                    self.queue.asyncAfter(deadline:.now() + 30) { [weak self] in
                        self?.finish(.failure(CloudTVError.offline))
                    }
                }
            }
        }, onCancel: {
            self.queue.async {
                self.cancelled = true
                self.finish(.failure(CancellationError()))
            }
        })
        try Task.checkCancellation()
        return try CloudTVLoginAddress.ticket(body,origin:origin)
    }

    private func receive(_ count: Int, header: Bool) {
        connection?.receive(minimumIncompleteLength:count, maximumLength:count) { [weak self] data,_,_,error in
            guard let self else { return }
            guard error == nil, let data, data.count == count else { self.finish(.failure(CloudTVError.offline)); return }
            guard header else { self.finish(.success(data)); return }
            let size = data.reduce(0) { ($0 << 8) | Int($1) }
            guard (2...16_384).contains(size) else { self.finish(.failure(CloudTVError.invalid)); return }
            self.receive(size,header:false)
        }
    }

    private func finish(_ value: Result<Data,Error>) {
        let continuation = result
        result = nil
        connection?.stateUpdateHandler = nil
        connection?.cancel()
        connection = nil
        continuation?.resume(with:value)
    }
}
