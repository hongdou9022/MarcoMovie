import Foundation
#if canImport(Security) && canImport(CryptoKit)
import Security
import CryptoKit

/// iPhone and iPad data station. No cookie jar, system credential lookup, network cache or redirect.
final class CloudTVRequest: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    struct Reply { let status: Int; let etag: String?; let revision: Int; let bytes: Data }
    private var bytes = Data()
    private var reply: HTTPURLResponse?
    private var completion: CheckedContinuation<Reply,Error>?
    private var session: URLSession?
    static func send(_ request: URLRequest) async throws -> Reply {
        let task = CloudTVRequest()
        return try await withCheckedThrowingContinuation { continuation in
            task.completion = continuation
            let conf = URLSessionConfiguration.ephemeral
            conf.httpShouldSetCookies = false; conf.httpCookieStorage = nil; conf.urlCredentialStorage = nil; conf.urlCache = nil
            conf.timeoutIntervalForRequest = 12; conf.timeoutIntervalForResource = 20
            let session = URLSession(configuration: conf, delegate: task, delegateQueue: nil)
            task.session = session; session.dataTask(with: request).resume()
        }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        self.reply = response as? HTTPURLResponse
        completionHandler(response.expectedContentLength > 4_194_304 ? .cancel : .allow)
    }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard bytes.count + data.count <= 4_194_304 else { dataTask.cancel(); return }; bytes.append(data)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let callback = completion; completion=nil; session.finishTasksAndInvalidate(); self.session=nil
        if let error { callback?.resume(throwing:error) }
        else if let r=reply { callback?.resume(returning:.init(status:r.statusCode,etag:r.value(forHTTPHeaderField:"ETag"),revision:Int(r.value(forHTTPHeaderField:"X-CloudTV-Revision") ?? "0") ?? 0,bytes:bytes)) }
        else { callback?.resume(throwing:CloudTVError.invalid) }
    }
}
public enum CloudTVError: Error { case invalid, offline, unauthorized, accountChanged, status(Int) }
private enum CloudTVVault {
    static func query(_ slot:String)->[String:Any] {[kSecClass as String:kSecClassGenericPassword,kSecAttrService as String:"com.cloud.movie.cloudtv.v2", kSecAttrAccount as String:slot]}
    static func read(_ slot:String)->Data? {var q=query(slot);q[kSecReturnData as String]=true;q[kSecMatchLimit as String]=kSecMatchLimitOne;var r:CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary,&r)==errSecSuccess ? r as? Data : nil}
    static func erase(_ slot:String){SecItemDelete(query(slot) as CFDictionary)}
    static func save(_ d:Data, _ slot:String)throws {let q=query(slot);let attrs:[String:Any]=[kSecValueData as String:d,kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let r=SecItemUpdate(q as CFDictionary,attrs as CFDictionary);if r==errSecSuccess{return}
        guard r==errSecItemNotFound,SecItemAdd(q.merging(attrs){_,b in b} as CFDictionary,nil)==errSecSuccess else{throw CloudTVError.offline}}
}
public actor CloudTVAccount {
    public static let shared = CloudTVAccount()
    private struct Session:Codable {var base:String;var id:String;var username:String;var kind:String;var access:String;var refresh:String;var deviceId:String?}
    private var current:Session?
    private var installation = UUID().uuidString
    private var generation=0
    private var latestMediaRefresh = UUID()
    private var refreshing:Task<Session,Error>?
    public init(){if let d=CloudTVVault.read("session"){current=try? JSONDecoder().decode(Session.self,from:d)}
        if let d=CloudTVVault.read("installation"),let v=String(data:d,encoding:.utf8){installation=v}else{try? CloudTVVault.save(Data(installation.utf8),"installation")}}
    private static let joinedStation = "cloudtv.updates.joined"
    public static var usesStationUpdates: Bool {
        CloudTVScope.shared.owner != nil || CloudTVScope.shared.loginExpired
            || UserDefaults.standard.bool(forKey: joinedStation)
    }
    public func restoreScope() {
        let defaults = UserDefaults.standard
        if current != nil || defaults.dictionaryRepresentation().keys.contains(where: { $0.hasPrefix("cloudtv.revision.") }) {
            defaults.set(true, forKey: Self.joinedStation)
        }
        if CloudTVScope.shared.owner != owner { CloudTVScope.shared.activate(owner) }
    }
    public var deviceId: String? { current?.deviceId }
    public var origin: String? { current?.base }
    public var username:String? {current?.username}
    public var owner:String? {current.map{SHA256.hash(data:Data(($0.base+"\n"+$0.id).utf8)).map{String(format:"%02x",$0)}.joined()}}
    private func save(_ value:Session?, expired:Bool = false){current=value;if let v=value {do{try CloudTVVault.save(try JSONEncoder().encode(v),"session")}catch{CloudTVVault.erase("session")}}
        else {
            CloudTVVault.erase("session")
            CloudTVScope.shared.activate(nil, expired: expired)
            DispatchQueue.main.async { NotificationCenter.default.post(name: .cloudTVSessionChanged, object: nil) }
        }}
    private static func base(_ raw:String)throws->URL {guard var u=URLComponents(string:raw.trimmingCharacters(in:.whitespacesAndNewlines)),
        u.scheme?.lowercased()=="https",let host=u.host,!host.isEmpty,u.user==nil,u.password==nil,u.query==nil,u.fragment==nil,u.path.isEmpty || u.path=="/" else{throw CloudTVError.invalid}
        u.path="";guard let result=u.url else{throw CloudTVError.invalid};return result}
    private static func send(_ origin:String,_ path:String,_ method:String,_ payload:Data?=nil,_ access:String?=nil,_ etag:String?=nil, _ matching:String?=nil, schema:Int?=nil) async throws->CloudTVRequest.Reply {
        guard path.hasPrefix("/api/v2/"),!path.contains(".."),let u=URL(string:path,relativeTo:try base(origin))?.absoluteURL else{throw CloudTVError.invalid}
        var r=URLRequest(url:u);r.httpMethod=method;r.httpBody=payload;r.setValue("application/json",forHTTPHeaderField:"Accept")
        if payload != nil {r.setValue("application/json",forHTTPHeaderField:"Content-Type")};if let access{r.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")}
        if schema == 2 { r.setValue("2",forHTTPHeaderField:"X-Library-Schema") }
        if let etag{r.setValue(etag,forHTTPHeaderField:"If-None-Match")};if let matching{r.setValue(matching,forHTTPHeaderField:"If-Match")};return try await CloudTVRequest.send(r)
    }
    private static func parse(_ r:CloudTVRequest.Reply)throws->[String:Any]{guard (200..<300).contains(r.status) else{throw CloudTVError.status(r.status)}
        guard let o=try JSONSerialization.jsonObject(with:r.bytes) as? [String:Any] else{throw CloudTVError.invalid};return o}
    public func login(origin:String, username:String, password:String, tablet:Bool) async throws {
        guard current==nil else{throw CloudTVError.accountChanged};generation+=1;let marker=generation
        let k=tablet ? "ios_pad":"ios_phone",b=try Self.base(origin).absoluteString
        let data=try JSONSerialization.data(withJSONObject:["username":username,"password":password,"installationId":installation,"clientKind":k])
        let v=try Self.parse(try await Self.send(b,"/api/v2/auth/login","POST",data))
        guard marker == generation, let user = v["user"] as? [String:Any],
              user["role"] as? String == "vip", let id = user["id"] as? String, !id.isEmpty,
              let device = v["deviceId"] as? String, !device.isEmpty,
              let ac = v["accessToken"] as? String, !ac.isEmpty,
              let rf = v["refreshToken"] as? String, !rf.isEmpty else { throw CloudTVError.invalid }
        let session = Session(base:b, id:id, username:username, kind:k, access:ac, refresh:rf, deviceId:device)
        try CloudTVVault.save(try JSONEncoder().encode(session), "session")
        current = session
        UserDefaults.standard.set(true, forKey: Self.joinedStation)
        CloudTVScope.shared.activate(owner)
        DispatchQueue.main.async { NotificationCenter.default.post(name: .cloudTVSessionChanged, object: nil) }
    }
    private func authorized(_ path:String,method:String="GET",payload:Data?=nil,etag:String?=nil,matching:String?=nil,schema:Int?=nil) async throws -> CloudTVRequest.Reply {
        guard let s=current else{throw CloudTVError.unauthorized};let g=generation
        let r=try await Self.send(s.base,path,method,payload,s.access,etag,matching,schema:schema);guard g==generation else{throw CloudTVError.accountChanged};if r.status != 401{return r}
        let fresh:Session
        if let now=current,now.access != s.access {fresh=now}
        else{if refreshing==nil{refreshing=Task {let data=try JSONSerialization.data(withJSONObject:["refreshToken":s.refresh]);let v=try Self.parse(try await Self.send(s.base,"/api/v2/auth/refresh","POST",data))
            guard let a=v["accessToken"] as? String,let f=v["refreshToken"] as? String else{throw CloudTVError.invalid};var next=s;next.access=a;next.refresh=f;return next}}
            guard let task=refreshing else{throw CloudTVError.unauthorized}
            do{fresh=try await task.value;guard g==generation else{throw CloudTVError.accountChanged};if current?.access == s.access { save(fresh);refreshing=nil }}
            catch{if g==generation{refreshing=nil;if case CloudTVError.status(let code)=error, [401,403].contains(code){generation+=1;save(nil, expired:true)}};throw error}}
        let again=try await Self.send(fresh.base,path,method,payload,fresh.access,etag,matching,schema:schema);guard g==generation else{throw CloudTVError.accountChanged};return again
    }
    func request(owner expected: String, path: String, method: String = "GET",
                 payload: Data? = nil, matching: String? = nil, etag: String? = nil, schema: Int? = nil) async throws -> CloudTVRequest.Reply {
        guard owner == expected else { throw CloudTVError.accountChanged }
        return try await authorized("/api/v2/me/" + path, method: method, payload: payload, etag: etag, matching: matching, schema:schema)
    }

    public func checkUpdate(device: CloudTVUpdateDevice, identity: CloudTVUpdateIdentity,
                            manual: Bool) async -> CloudTVUpdateResult {
        let scope = CloudTVScope.shared
        guard identity == scope.updateIdentity, identity.owner == owner, !Task.isCancelled else { return .signedOut }
        do {
            let reply: CloudTVRequest.Reply
            let joined = Self.usesStationUpdates || UserDefaults.standard.dictionaryRepresentation().keys.contains {
                $0.hasPrefix("cloudtv.revision.")
            }
            let route = CloudTVUpdateRoute.select(signedIn: current != nil, kind: current?.kind,
                                                   deviceID: deviceId, previouslyJoined: joined, manual: manual)
            switch route {
            case .station:
                guard let expected = identity.owner else { return .signedOut }
                reply = try await request(owner: expected, path: device.path)
            case .publicIndex:
                // This is never a fallback for a station error, 404, logout or disabled policy.
                guard let url = URL(string: CloudTVUpdatePolicy.indexURL) else { return .invalid }
                reply = try await CloudTVRequest.send(URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData))
            case .denied: return .signedOut
            }
            guard identity == scope.updateIdentity, identity.owner == owner, !Task.isCancelled else { return .signedOut }
            return CloudTVUpdatePolicy.response(status: reply.status, bytes: reply.bytes,
                                                device: device, standalone: route == .publicIndex)
        } catch {
            return owner == identity.owner ? .unavailable : .signedOut
        }
    }

    public func registeredDevices() async throws -> [CloudTVDevice] {
        let reply = try await authorized("/api/v2/me/devices")
        guard reply.status == 200 else { throw CloudTVError.status(reply.status) }
        return try JSONDecoder().decode([CloudTVDevice].self, from: reply.bytes)
    }

    public func revoke(_ id: String, owner expected: String) async throws {
        guard id != current?.deviceId, UUID(uuidString: id) != nil else { throw CloudTVError.invalid }
        let reply = try await request(owner: expected, path: "devices/" + id, method: "DELETE")
        guard (200..<300).contains(reply.status) else { throw CloudTVError.status(reply.status) }
    }

    public func changePassword(currentPassword: String, newPassword: String, owner expected: String) async throws {
        let body = try JSONSerialization.data(withJSONObject: ["currentPassword":currentPassword,"newPassword":newPassword])
        let result = try await request(owner: expected, path: "password", method: "POST", payload: body)
        _ = try Self.parse(result)
        generation += 1
        refreshing?.cancel()
        refreshing = nil
        save(nil)
    }

    public static func televisionTicket(_ raw: String, origin: String) throws -> String {
        guard let url = URLComponents(string: raw), url.scheme == "cloudtv", url.host == "login",
              url.user == nil, url.password == nil, url.port == nil, url.fragment == nil, url.path.isEmpty,
              let fields = url.queryItems, fields.count == 2,
              let server = fields.first(where: { $0.name == "server" })?.value,
              try base(server) == base(origin), let ticket = fields.first(where: { $0.name == "ticket" })?.value,
              ticket.range(of: "^[0-9a-f]{64}$", options: .regularExpression) != nil else { throw CloudTVError.invalid }
        return ticket
    }

    public func approveTV(_ raw: String, owner expected: String) async throws {
        guard let current, owner == expected else { throw CloudTVError.accountChanged }
        let opening = generation
        let ticket: String
        if raw.hasPrefix("cloudtv://login?host=") {
            let address = try CloudTVLoginAddress(raw)
            ticket = try await CloudTVLoginExchange().read(address, origin:current.base)
        } else { ticket = try Self.televisionTicket(raw, origin:current.base) }
        try Task.checkCancellation()
        guard generation == opening, owner == expected, !IOSStorageManager.shared.isPrivateSpaceActive else {
            throw CloudTVError.accountChanged
        }
        let payload = try JSONSerialization.data(withJSONObject: ["ticket":ticket])
        _ = try Self.parse(try await authorized("/api/v2/auth/tv/approve", method:"POST", payload:payload))
    }

    public func refreshPrivateSettings(owner expected: String) async -> String {
        guard owner == expected else { return "登录已变更" }
        // A foreground refresh can overlap the account panel's explicit refresh.
        let mediaRefresh = UUID()
        latestMediaRefresh = mediaRefresh
        var notes = [String]()
        for name in ["media", "drive"] {
            guard owner == expected else { return "登录已变更" }
            let label = name == "media" ? "管理员元数据" : "个人网盘"
            do {
                let reply = try await request(owner: expected, path: name + "-settings/device")
                if name == "media", latestMediaRefresh != mediaRefresh { continue }
                guard reply.status == 200 else {
                    if reply.status == 403 {
                        if name == "media" { CloudTVScope.shared.apply(nil, owner: expected) }
                        else { CloudTVScope.shared.apply(drives: [:], owner: expected) }
                        notes.append(label + "未向本设备开放")
                        continue
                    }
                    throw CloudTVError.status(reply.status)
                }
                if name == "media" {
                    let profile = try JSONDecoder().decode(CloudTVMetadata.self, from: reply.bytes)
                    guard profile.valid else { throw CloudTVError.invalid }
                    CloudTVScope.shared.apply(profile, owner: expected)
                    notes.append("TMDB " + (profile.tmdb.language ?? "未启用"))
                } else {
                    let value = try JSONDecoder().decode(CloudTVDrives.self, from: reply.bytes)
                    guard value.valid else { throw CloudTVError.invalid }
                    CloudTVScope.shared.apply(drives: value.drives, owner: expected)
                    notes.append("网站网盘 \(value.drives.count) 项")
                }
            } catch { notes.append(label + "刷新失败") }
        }
        return notes.joined(separator: " · ")
    }

    public func subscription(etag:String?) async throws -> (owner:String,raw:String?,etag:String?,revision:Int) {
        guard let o=owner else{throw CloudTVError.unauthorized};let r=try await authorized("/api/v2/me/subscription/config",etag:etag)
        if r.status == 304, etag != nil { return (o,nil,etag,r.revision) }
        guard r.status == 200 else { throw CloudTVError.status(r.status) }
        guard r.revision > 0, let tag = r.etag, !tag.isEmpty,
              let raw = String(data: r.bytes, encoding: .utf8) else { throw CloudTVError.invalid }
        return (o,raw,tag,r.revision)
    }
    public func preferences(local:Data,delta:Data,expected:Data?=nil,resolution:Int=0) async throws -> Data {
        guard let s=current else{throw CloudTVError.unauthorized};let originGeneration=generation
        guard let localJSON=try JSONSerialization.jsonObject(with:local) as? [String:Any],let dirty=try JSONSerialization.jsonObject(with:delta) as? [String:Any] else{throw CloudTVError.invalid}
        let boot=try JSONSerialization.data(withJSONObject:["fields":localJSON]);var profile=try Self.parse(try await authorized("/api/v2/me/settings/bootstrap",method:"POST",payload:boot));let path="/api/v2/me/settings/"+s.kind
        let prior = try expected.flatMap { try JSONSerialization.jsonObject(with:$0) as? [String:Any] } ?? [:]
        if resolution != 2 && !dirty.isEmpty {for attempt in 0..<2 {
            if resolution==0, let remote=profile["fields"] as? [String:Any] {for (key,new) in dirty {if let old=prior[key],let value=remote[key],!NSDictionary(dictionary:["v":old]).isEqual(to:["v":value]),!NSDictionary(dictionary:["v":new]).isEqual(to:["v":value]){throw CloudTVError.status(409)}}}
            guard let v=profile["revision"] as? Int else{throw CloudTVError.invalid}
            let r=try await authorized(path,method:"PATCH",payload:delta,matching:"\"\(v)\"");if r.status==412 && attempt==0{profile=try Self.parse(try await authorized(path));continue};profile=try Self.parse(r);break}}
        guard originGeneration==generation,let fields=profile["fields"] as? [String:Any] else{throw CloudTVError.accountChanged};return try JSONSerialization.data(withJSONObject:fields)
    }
    public func devices() async throws -> Data {let r=try await authorized("/api/v2/pairs");guard r.status==200 else{throw CloudTVError.status(r.status)};return r.bytes}
    public func sendPlayback(_ ref:Data) async throws -> String {let r=try Self.parse(try await authorized("/api/v2/pushes",method:"POST",payload:ref));guard let msg=r["messageId"] as? String else{throw CloudTVError.invalid};return msg}
    public func outcome(_ id:String) async throws -> String {guard UUID(uuidString:id) != nil else{throw CloudTVError.invalid};let r=try Self.parse(try await authorized("/api/v2/pushes/"+id));return r["status"] as? String ?? "failed"}
    public func pair(code:String) async throws {let b=try JSONSerialization.data(withJSONObject:["code":code.trimmingCharacters(in:.whitespacesAndNewlines)]);_=try Self.parse(try await authorized("/api/v2/pairs",method:"POST",payload:b))}
    public func logout() async {let s=current;generation+=1;refreshing?.cancel();refreshing=nil;save(nil);if let s{_=try? await Self.send(s.base,"/api/v2/auth/logout","POST",Data("{}".utf8),s.access)}}
}
#endif
