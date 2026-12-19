import UIKit
import MarcoIOSCore

/// The existing storage manager rebuilds the playable catalog; a managed entry never contains a login URL.
@MainActor
final class CloudTVAccountPanel: UITableViewController {
    private let store: AppStateStore
    private let account = CloudTVAccount.shared
    private var user: String?
    private var busy = false
    private var note = "托管订阅与手工资源分开保存。"
    init(store: AppStateStore) { self.store=store; super.init(style:.insetGrouped) }
    required init?(coder:NSCoder) { return nil }
    override func viewDidLoad(){super.viewDidLoad();title="CloudTV 账号";Task{await update()}}
    private func update() async {user=await account.username;tableView.reloadData()}
    override func tableView(_ tableView:UITableView, numberOfRowsInSection section:Int)->Int {user==nil ? 1:4}
    override func tableView(_ tableView:UITableView, titleForHeaderInSection section:Int)->String? {user.map{"当前账号："+$0} ?? "尚未登录"}
    override func tableView(_ tableView:UITableView, titleForFooterInSection section:Int)->String? {note}
    override func tableView(_ tableView:UITableView,cellForRowAt indexPath:IndexPath)->UITableViewCell{
        let c=UITableViewCell(style:.default,reuseIdentifier:nil)
        c.textLabel?.text=user==nil ? "登录 CloudTV":["更新托管订阅","配对电视（输入配对码）","退出账号","处理设置冲突"][indexPath.row]
        c.accessoryType = .disclosureIndicator;c.isUserInteractionEnabled = !busy;return c
    }
    private func perform(_ block:@escaping () async throws -> String) {
        guard !busy else{return};busy=true;tableView.reloadData()
        Task { do{note=try await block()}catch{note="未完成。请检查服务配置、登录状态或网络。"};busy=false;await update() }
    }
    private func portableValues()->[String:Any] {
        let prefs=store.storage.publicPreferences(), dm=store.storage.danmuSettings()
        return ["theme":prefs.appThemeMode.rawValue,"videoEngine":prefs.playerKernel == "avkit" ? "avplayer" : "range_proxy","playbackSpeed":prefs.playSpeed,"skipIntroSeconds":prefs.skipIntroSec,"skipOutroSeconds":prefs.skipOutroSec,
            "danmuEnabled":dm.enabled,"danmuSize":max(0.5,min(3,dm.fontSize/20)),"danmuOpacity":max(0,min(1,dm.opacity)),
            "danmuArea":max(0.1,min(1,dm.displayArea)),"danmuBlockedWords":Array(dm.blockRules.prefix(100)).map{String($0.prefix(80))}]
    }
    private func synchronization(_ resolution:Int=0) async throws -> String {
        guard let key=await account.owner else{throw CloudTVError.unauthorized}
        let id="cloudtv-managed:"+key
        let old=store.storage.subscriptions().first(where:{$0.id==id})
        let etagKey="cloudtv.etag."+key
        let observed=portableValues()
        let base="cloudtv.prefbaseline."+key
        let previous=UserDefaults.standard.dictionary(forKey:base)
        let delta=previous.map { prior in observed.filter{ !NSDictionary(dictionary:["v":prior[$0.key] ?? NSNull()]).isEqual(to:["v":$0.value]) } } ?? [:]
        let fields=try await account.preferences(local:try JSONSerialization.data(withJSONObject:observed),delta:try JSONSerialization.data(withJSONObject:delta),expected:UserDefaults.standard.data(forKey:base+".remote"),resolution:resolution)
        guard await account.owner==key,let fresh=try JSONSerialization.jsonObject(with:fields) as? [String:Any] else{throw CloudTVError.accountChanged}
        store.storage.updatePublicPreferences { prefs in
            if let x=fresh["theme"] as? String,let mode=AppThemeMode(rawValue:x){prefs.appThemeMode=mode}
            if let engine=fresh["videoEngine"] as? String{if engine=="avplayer"{prefs.playerKernel="avkit"}else if engine=="range_proxy"{prefs.playerKernel="range_proxy"}}
            if let x=fresh["playbackSpeed"] as? Double{prefs.playSpeed=x}
            if let x=fresh["skipIntroSeconds"] as? Int{prefs.skipIntroSec=x}
            if let x=fresh["skipOutroSeconds"] as? Int{prefs.skipOutroSec=x}
        }
        var dm=store.storage.danmuSettings()
        if let v=fresh["danmuEnabled"] as? Bool{dm.enabled=v}
        if let v=fresh["danmuSize"] as? Double{dm.fontSize=max(10,min(60,v*20))}
        if let v=fresh["danmuOpacity"] as? Double{dm.opacity=max(0,min(1,v))}
        if let v=fresh["danmuArea"] as? Double{dm.displayArea=max(0.1,min(1,v))}
        if let v=fresh["danmuBlockedWords"] as? [String]{dm.blockRules=v}
        store.storage.saveDanmuSettings(dm)
        UserDefaults.standard.set(portableValues(),forKey:base);UserDefaults.standard.set(fields,forKey:base+".remote")
        let result=try await account.subscription(etag:old==nil ? nil : UserDefaults.standard.string(forKey:etagKey))
        guard result.owner==key, await account.owner==key else{throw CloudTVError.accountChanged}
        UserDefaults.standard.set(result.revision,forKey:"cloudtv.revision."+key)
        guard let raw=result.raw else{return "订阅未变化"}
        guard let d=raw.data(using:.utf8),let json=try JSONSerialization.jsonObject(with:d) as? [String:Any],let sites=json["sites"] as? [[String:Any]] else{throw CloudTVError.invalid}
        if sites.isEmpty {if old != nil {store.storage.removeSubscription(id:id)}}
        else{_ = try store.storage.upsertSubscription(id:id,name:"CloudTV · "+(user ?? ""),url:"",rawContent:raw,group:"CloudTV",isPrivate:false,enabled:true)}
        store.reloadConfig()
        UserDefaults.standard.set(result.etag,forKey:etagKey)
        return "已同步 \(sites.count) 条线路"
    }
    override func tableView(_ tableView:UITableView,didSelectRowAt indexPath:IndexPath){
        tableView.deselectRow(at:indexPath,animated:true)
        if user==nil {
            let p=UIAlertController(title:"登录 CloudTV",message:"请输入自己的 HTTPS 数据站地址。",preferredStyle:.alert)
            p.addTextField{$0.placeholder="https://";$0.keyboardType = .URL;$0.autocapitalizationType = .none}
            p.addTextField{$0.placeholder="用户名";$0.autocapitalizationType = .none}
            p.addTextField{$0.placeholder="密码";$0.isSecureTextEntry=true;$0.textContentType = .password}
            p.addAction(UIAlertAction(title:"取消",style:.cancel));p.addAction(UIAlertAction(title:"登录",style:.default){[weak self] _ in
                guard let self,let fields=p.textFields else{return}
                let address=fields[0].text ?? "",name=fields[1].text ?? "",pass=fields[2].text ?? "";fields[2].text=""
                self.perform {try await self.account.login(origin:address,username:name,password:pass,tablet:UIDevice.current.userInterfaceIdiom == .pad)
                    self.user=await self.account.username;return try await self.synchronization()}
            });present(p,animated:true);return
        }
        switch indexPath.row {
        case 0:perform{try await self.synchronization()}
        case 1:
            let p=UIAlertController(title:"电视配对码",message:"在同一账号的 Android TV 上生成配对码。",preferredStyle:.alert)
            p.addTextField{$0.placeholder="配对码";$0.autocapitalizationType = .allCharacters}
            p.addAction(UIAlertAction(title:"取消",style:.cancel));p.addAction(UIAlertAction(title:"配对",style:.default){[weak self] _ in
                guard let self else{return};let code=p.textFields?.first?.text ?? "";self.perform{try await self.account.pair(code:code);return "请在电视上确认"}
            });present(p,animated:true)
        case 3:
            let q=UIAlertController(title:"选择同步方向", message:"采用服务器会替换尚未上传的本机偏好。取消不会修改任何一方。", preferredStyle:.alert)
            q.addAction(UIAlertAction(title:"取消",style:.cancel))
            q.addAction(UIAlertAction(title:"保留本机改动",style:.default){[weak self] _ in guard let self else{return};self.perform{try await self.synchronization(1)}})
            q.addAction(UIAlertAction(title:"采用服务器",style:.destructive){[weak self] _ in guard let self else{return};self.perform{try await self.synchronization(2)}})
            present(q,animated:true)
        default:perform {let key=await self.account.owner;await self.account.logout();if let key {
            self.store.storage.removeSubscription(id:"cloudtv-managed:"+key);self.store.reloadConfig();UserDefaults.standard.removeObject(forKey:"cloudtv.prefbaseline."+key);UserDefaults.standard.removeObject(forKey:"cloudtv.prefbaseline."+key+".remote");UserDefaults.standard.removeObject(forKey:"cloudtv.revision."+key);UserDefaults.standard.removeObject(forKey:"cloudtv.etag."+key)}
            return "已退出，手工资源未变" }
        }
    }
}
