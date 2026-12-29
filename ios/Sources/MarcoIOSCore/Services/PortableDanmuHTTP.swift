// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(CoreFoundation)
import CoreFoundation
#endif
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A single isolated request. The serial delegate limits the decompressed body
/// while receiving it; no default credential, cookie, cache or redirect handling.
final class PortableDanmuHTTP: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let limit = 4 * 1024 * 1024
    static let failure = #"{"error":"unavailable"}"#
    private let request: PortableDanmuRequest
    private var data = Data()
    private var reply: HTTPURLResponse?
    private var continuation: CheckedContinuation<String, Never>?
    private let lock = NSLock()
    private var task: URLSessionDataTask?
    private var cancelled = false

    init(_ request: PortableDanmuRequest) { self.request = request }

    func send() async -> String {
        guard !Task.isCancelled, let url = try? request.endpoint() else { return Self.failure }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpCookieStorage = nil
        cfg.httpShouldSetCookies = false
        cfg.urlCredentialStorage = nil
        cfg.urlCache = nil
        cfg.timeoutIntervalForResource = Double(request.timeout) / 1000
        cfg.timeoutIntervalForRequest = cfg.timeoutIntervalForResource
        let session = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData,
                             timeoutInterval: cfg.timeoutIntervalForResource)
        req.httpMethod = request.method
        req.httpShouldHandleCookies = false
        for (key, value) in request.headers { req.setValue(value, forHTTPHeaderField: key) }
        if request.method == "POST" { req.httpBody = Data(request.body.utf8) }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { waiter in
                lock.lock()
                defer { lock.unlock() }
                guard !cancelled else { waiter.resume(returning: Self.failure); return }
                continuation = waiter
                task = session.dataTask(with: req)
                task?.resume()
            }
        } onCancel: { self.cancel() }
    }

    private func cancel() {
        lock.lock()
        cancelled = true
        let running = task
        lock.unlock()
        running?.cancel()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let http = response as? HTTPURLResponse, !(300..<400).contains(http.statusCode),
              response.expectedContentLength <= Self.limit else { completionHandler(.cancel); return }
        reply = http
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
        guard chunk.count <= Self.limit - data.count else {
            reply = nil
            dataTask.cancel()
            return
        }
        data.append(chunk)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let waiter = continuation
        continuation = nil
        self.task = nil
        lock.unlock()
        guard error == nil, let http = reply else { waiter?.resume(returning: Self.failure); return }
        waiter?.resume(returning: Self.response(http, data: data, binary: request.binary))
    }

    static func retrySeconds(_ raw: String, now: Date = Date()) -> Int {
        if let n = Int(raw) { return min(86400, max(0, n)) }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = TimeZone(secondsFromGMT: 0)
        format.dateFormat = "EEE',' dd MMM yyyy HH':'mm':'ss z"
        guard let date = format.date(from: raw) else { return 0 }
        return min(86400, max(0, Int(ceil(date.timeIntervalSince(now)))))
    }

    static func response(_ http: HTTPURLResponse, data: Data, binary: Bool) -> String {
        guard data.count <= limit, !(300..<400).contains(http.statusCode) else { return failure }
        var headers = ["content-type": http.value(forHTTPHeaderField: "Content-Type") ?? ""]
        if http.url?.host == "acs.youku.com", let cookies = http.value(forHTTPHeaderField: "Set-Cookie") {
            let pairs = cookies.components(separatedBy: CharacterSet(charactersIn: ",;"))
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter { $0.range(of: #"^_m_h5_tk(?:_enc)?=[a-zA-Z0-9_.%-]+$"#, options: .regularExpression) != nil }
            if !pairs.isEmpty { headers["set-cookie"] = pairs.joined(separator: ";") + ";" }
        }
        let delay = http.value(forHTTPHeaderField: "Retry-After").map { retrySeconds($0) } ?? 0
        var value: [String: Any] = ["status": http.statusCode, "headers": headers, "retryAfter": delay]
        if binary { value["bodyBase64"] = data.base64EncodedString() }
        else if http.url?.host == "pl.hd.sohu.com" {
            #if canImport(CoreFoundation)
            let gb = CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
            let encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(gb))
            #else
            let encoding = String.Encoding.utf8
            #endif
            value["bodyText"] = String(data: data, encoding: encoding) ?? ""
        } else { value["bodyText"] = String(decoding: data, as: UTF8.self) }
        guard let payload = try? JSONSerialization.data(withJSONObject: value) else { return failure }
        return String(decoding: payload, as: UTF8.self)
    }
}
