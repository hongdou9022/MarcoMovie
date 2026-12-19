import Foundation
#if canImport(Security) && canImport(CryptoKit)
import Security
import CryptoKit

/// iPhone and iPad data station. No cookie jar, system credential lookup, network cache or redirect.
private final class CloudTVRequest: NSObject, URLSessionDataDelegate, @unchecked Sendable {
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
    static func query(_ slot:String)->[String:Any] {[kSecClass as String:kSecClassGenericPassword,kSecAttrService as String:"com.pilipala.marcoMovie.cloudtv.v2", kSecAttrAccount as String:slot]}
    static func read(_ slot:String)->Data? {var q=query(slot);q[kSecReturnData as String]=true;q[kSecMatchLimit as String]=kSecMatchLimitOne;var r:CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary,&r)==errSecSuccess ? r as? Data : nil}
    static func erase(_ slot:String){SecItemDelete(query(slot) as CFDictionary)}
    static func save(_ d:Data, _ slot:String)throws {let q=query(slot);let attrs:[String:Any]=[kSecValueData as String:d,kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let r=SecItemUpdate(q as CFDictionary,attrs as CFDictionary);if r==errSecSuccess{return}
        guard r==errSecItemNotFound,SecItemAdd(q.merging(attrs){_,b in b} as CFDictionary,nil)==errSecSuccess else{throw CloudTVError.offline}}
}
public actor CloudTVAccount {
    public static let shared = CloudTVAccount()
    private struct Session:Codable {var base:String;var id:String;var username:String;var kind:String;var access:String;var refresh:String}
    private var current:Session?
    private var installation = UUID().uuidString
    private var generation=0
    private var refreshing:Task<Session,Error>?
    public init(){if let d=CloudTVVault.read("session"){current=try? JSONDecoder().decode(Session.self,from:d)}
        if let d=CloudTVVault.read("installation"),let v=String(data:d,encoding:.utf8){installation=v}else{try? CloudTVVault.save(Data(installation.utf8),"installation")}}
    public var username:String? {current?.username}
    public var owner:String? {current.map{SHA256.hash(data:Data(($0.base+"\n"+$0.id).utf8)).map{String(format:"%02x",$0)}.joined()}}
    private func save(_ value:Session?){current=value;if let v=value {do{try CloudTVVault.save(try JSONEncoder().encode(v),"session")}catch{CloudTVVault.erase("session")}}
        else{CloudTVVault.erase("session")}}
    private static func base(_ raw:String)throws->URL {guard var u=URLComponents(string:raw.trimmingCharacters(in:.whitespacesAndNewlines)),
        u.scheme?.lowercased()=="https",let host=u.host,!host.isEmpty,u.user==nil,u.password==nil,u.query==nil,u.fragment==nil,u.path.isEmpty || u.path=="/" else{throw CloudTVError.invalid}
        u.path="";guard let result=u.url else{throw CloudTVError.invalid};return result}
    private static func send(_ origin:String,_ path:String,_ method:String,_ payload:Data?=nil,_ access:String?=nil,_ etag:String?=nil, _ matching:String?=nil) async throws->CloudTVRequest.Reply {
        guard path.hasPrefix("/api/v2/"),!path.contains(".."),let u=URL(string:path,relativeTo:try base(origin))?.absoluteURL else{throw CloudTVError.invalid}
        var r=URLRequest(url:u);r.httpMethod=method;r.httpBody=payload;r.setValue("application/json",forHTTPHeaderField:"Accept")
        if payload != nil {r.setValue("application/json",forHTTPHeaderField:"Content-Type")};if let access{r.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")}
        if let etag{r.setValue(etag,forHTTPHeaderField:"If-None-Match")};if let matching{r.setValue(matching,forHTTPHeaderField:"If-Match")};return try await CloudTVRequest.send(r)
    }
    private static func parse(_ r:CloudTVRequest.Reply)throws->[String:Any]{guard (200..<300).contains(r.status) else{throw CloudTVError.status(r.status)}
        guard let o=try JSONSerialization.jsonObject(with:r.bytes) as? [String:Any] else{throw CloudTVError.invalid};return o}
    public func login(origin:String, username:String, password:String, tablet:Bool) async throws {
        guard current==nil else{throw CloudTVError.accountChanged};generation+=1;let marker=generation
        let k=tablet ? "ios_pad":"ios_phone",b=try Self.base(origin).absoluteString
        let data=try JSONSerialization.data(withJSONObject:["username":username,"password":password,"installationId":installation,"clientKind":k])
        let v=try Self.parse(try await Self.send(b,"/api/v2/auth/login","POST",data))
        guard marker==generation,let user=v["user"] as? [String:Any],let id=user["id"] as? String,let ac=v["accessToken"] as? String,let rf=v["refreshToken"] as? String else{throw CloudTVError.invalid}
        save(.init(base:b,id:id,username:username,kind:k,access:ac,refresh:rf))
    }
    private func authorized(_ path:String,method:String="GET",payload:Data?=nil,etag:String?=nil,matching:String?=nil) async throws -> CloudTVRequest.Reply {
        guard let s=current else{throw CloudTVError.unauthorized};let g=generation
        let r=try await Self.send(s.base,path,method,payload,s.access,etag,matching);guard g==generation else{throw CloudTVError.accountChanged};if r.status != 401{return r}
        let fresh:Session
        if let now=current,now.access != s.access {fresh=now}
        else{if refreshing==nil{refreshing=Task {let data=try JSONSerialization.data(withJSONObject:["refreshToken":s.refresh]);let v=try Self.parse(try await Self.send(s.base,"/api/v2/auth/refresh","POST",data))
            guard let a=v["accessToken"] as? String,let f=v["refreshToken"] as? String else{throw CloudTVError.invalid};var next=s;next.access=a;next.refresh=f;return next}}
            guard let task=refreshing else{throw CloudTVError.unauthorized}
            do{fresh=try await task.value;guard g==generation else{throw CloudTVError.accountChanged};save(fresh);refreshing=nil}
            catch{if g==generation{refreshing=nil;if case CloudTVError.status(401)=error{generation+=1;save(nil)}};throw error}}
        let again=try await Self.send(fresh.base,path,method,payload,fresh.access,etag,matching);guard g==generation else{throw CloudTVError.accountChanged};return again
    }
    public func subscription(etag:String?) async throws -> (owner:String,raw:String?,etag:String?,revision:Int) {
        guard let o=owner else{throw CloudTVError.unauthorized};let r=try await authorized("/api/v2/me/subscription/config",etag:etag)
        if r.status==304{return(o,nil,etag,r.revision)};let v=try Self.parse(r);guard let sites=v["sites"] as? [[String:Any]],let raw=String(data:r.bytes,encoding:.utf8)else{throw CloudTVError.invalid}
        let keys=sites.compactMap{$0["key"] as? String};guard keys.count==sites.count,keys.allSatisfy({$0.hasPrefix("ct_")}),Set(keys).count==keys.count else{throw CloudTVError.invalid};return(o,raw,r.etag,r.revision)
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
    /// Returns only the authenticated catalog's allowlisted origin; native playback never copies API credentials there.
    public func danmuOrigin(for subscription:String) async throws -> String? {
        guard let o=owner, subscription=="cloudtv-managed:"+o else{return nil}
        let reply=try Self.parse(try await authorized("/api/v2/me/danmu-provider"))
        guard owner==o,reply["credentials"] as? String == "none",let raw=reply["origin"] as? String else{return nil}
        return try Self.base(raw).absoluteString
    }
    public func devices() async throws -> Data {let r=try await authorized("/api/v2/pairs");guard r.status==200 else{throw CloudTVError.status(r.status)};return r.bytes}
    public func sendPlayback(_ ref:Data) async throws -> String {let r=try Self.parse(try await authorized("/api/v2/pushes",method:"POST",payload:ref));guard let msg=r["messageId"] as? String else{throw CloudTVError.invalid};return msg}
    public func outcome(_ id:String) async throws -> String {guard UUID(uuidString:id) != nil else{throw CloudTVError.invalid};let r=try Self.parse(try await authorized("/api/v2/pushes/"+id));return r["status"] as? String ?? "failed"}
    public func pair(code:String) async throws {let b=try JSONSerialization.data(withJSONObject:["code":code.trimmingCharacters(in:.whitespacesAndNewlines)]);_=try Self.parse(try await authorized("/api/v2/pairs",method:"POST",payload:b))}
    public func logout() async {let s=current;generation+=1;refreshing?.cancel();refreshing=nil;save(nil);if let s{_=try? await Self.send(s.base,"/api/v2/auth/logout","POST",Data("{}".utf8),s.access)}}
}
#endif
