import UIKit
import MarcoIOSCore

/// The existing storage manager rebuilds the playable catalog; a managed entry never contains a login URL.
@MainActor
final class CloudTVAccountPanel: UITableViewController {
    private let store: AppStateStore
    private let account = CloudTVAccount.shared
    private var user: String?
    private var busy = false
    private var note = "登录大会员账号后可更新网站线路。手工资源与本机授权独立保留。"
    private var rows: [String] {
        guard !store.isPrivacySpaceUnlocked else { return [] }
        return user == nil ? ["登录 CloudTV","我的追剧"] : ["刷新网站线路与设置", "账号设备", "扫码登录电视", "输入电视配对码",
                                           "记录与同步", "线路评分与搜索统计", "修改密码", "处理设置冲突", "退出账号"]
    }

    init(store: AppStateStore) { self.store = store; super.init(style: .insetGrouped) }
    required init?(coder: NSCoder) { return nil }
    override func viewDidLoad() {
        super.viewDidLoad()
        title = "账号与设备"
        tableView.cellLayoutMarginsFollowReadableWidth = true
    }
    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        Task { await update() }
    }
    private func update() async { user = await account.username; tableView.reloadData() }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { rows.count }
    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        if store.isPrivacySpaceUnlocked { return "隐私空间" }
        return user.map { "大会员 · " + $0 } ?? "尚未登录"
    }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if store.isPrivacySpaceUnlocked { return "退出隐私空间后可管理网站账号。" }
        return busy ? "处理中…" : note
    }
    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        cell.textLabel?.text = rows[indexPath.row]
        cell.textLabel?.numberOfLines = 0
        cell.accessoryType = .disclosureIndicator
        cell.isUserInteractionEnabled = !busy
        return cell
    }
    private func perform(_ block: @escaping () async throws -> String) {
        guard !busy, !store.isPrivacySpaceUnlocked else { return }
        busy = true
        tableView.reloadData()
        Task {
            do { note = try await block() }
            catch CloudTVError.status(403) { note = "此操作需要大会员账号和已授权的设备。" }
            catch CloudTVError.status(401) { note = "登录信息无效，请重新登录。" }
            catch CloudTVError.status(409) { note = "设置有冲突，请核对后选择同步方向。" }
            catch CloudTVError.status(429) { note = "请求过于频繁，请稍后重试。" }
            catch { note = "未完成，请检查网站地址、登录状态和网络。本机记录已保留。" }
            busy = false
            await update()
        }
    }
    private func portableValues()->[String:Any] {
        let prefs=store.storage.publicPreferences(), dm=store.storage.publicDanmuSettings()
        return ["theme":prefs.appThemeMode.rawValue,"videoEngine":prefs.playerKernel == "avkit" ? "avplayer" : "range_proxy","playbackSpeed":prefs.playSpeed,"skipIntroSeconds":prefs.skipIntroSec,"skipOutroSeconds":prefs.skipOutroSec,
            "danmuEnabled":dm.enabled,"danmuSize":max(0.5,min(3,dm.fontSize/20)),"danmuOpacity":max(0,min(1,dm.opacity)),
            "danmuArea":max(0.1,min(1,dm.displayArea)),"danmuBlockedWords":Array(dm.blockRules.prefix(100)).map{String($0.prefix(80))}]
    }
    private func synchronization(_ resolution:Int=0) async throws -> String {
        guard let key=await account.owner else{throw CloudTVError.unauthorized}
        let catalog: String
        async let deviceSettings = account.refreshPrivateSettings(owner: key)
        do { catalog = try await store.refreshCloudCatalog(owner: key) }
        catch { catalog = "线路刷新失败，保留已有缓存" }
        let services = await deviceSettings
        Task { await CloudTVLibrary.shared.synchronize(owner: key) }
        guard await account.owner == key else { throw CloudTVError.accountChanged }
        let status = [catalog, services, "未下发的网盘使用本机授权"].joined(separator: "\n")
        do {
            try await syncPreferences(key: key, resolution: resolution)
            store.applyStoredTheme()
            return status + "\n偏好已同步"
        } catch CloudTVError.status(409) { return status + "\n偏好有冲突，请选择处理设置冲突。" }
        catch { return status + "\n偏好暂未同步。" }
    }

    private func syncPreferences(key: String, resolution: Int) async throws {
        let observed=portableValues()
        let base="cloudtv.prefbaseline."+key
        let previous=UserDefaults.standard.dictionary(forKey:base)
        let delta=previous.map { prior in observed.filter{ !NSDictionary(dictionary:["v":prior[$0.key] ?? NSNull()]).isEqual(to:["v":$0.value]) } } ?? [:]
        let fields=try await account.preferences(local:try JSONSerialization.data(withJSONObject:observed),delta:try JSONSerialization.data(withJSONObject:delta),expected:UserDefaults.standard.data(forKey:base+".remote"),resolution:resolution)
        guard await account.owner==key,let fresh=try JSONSerialization.jsonObject(with:fields) as? [String:Any] else{throw CloudTVError.accountChanged}
        // Do not overwrite settings changed in another scene while this request was in flight.
        guard !store.isPrivacySpaceUnlocked, NSDictionary(dictionary:observed).isEqual(to:portableValues()) else {
            throw CloudTVError.status(409)
        }
        store.storage.updatePublicPreferences { prefs in
            if let x=fresh["theme"] as? String,let mode=AppThemeMode(rawValue:x){prefs.appThemeMode=mode}
            if let engine=fresh["videoEngine"] as? String{if engine=="avplayer"{prefs.playerKernel="avkit"}else if engine=="range_proxy"{prefs.playerKernel="range_proxy"}}
            if let x=fresh["playbackSpeed"] as? Double{prefs.playSpeed=x}
            if let x=fresh["skipIntroSeconds"] as? Int{prefs.skipIntroSec=x}
            if let x=fresh["skipOutroSeconds"] as? Int{prefs.skipOutroSec=x}
        }
        var dm=store.storage.publicDanmuSettings()
        if let v=fresh["danmuEnabled"] as? Bool{dm.enabled=v}
        if let v=fresh["danmuSize"] as? Double{dm.fontSize=max(10,min(60,v*20))}
        if let v=fresh["danmuOpacity"] as? Double{dm.opacity=max(0,min(1,v))}
        if let v=fresh["danmuArea"] as? Double{dm.displayArea=max(0.1,min(1,v))}
        if let v=fresh["danmuBlockedWords"] as? [String]{dm.blockRules=v}
        store.storage.savePublicDanmuSettings(dm)
        UserDefaults.standard.set(portableValues(),forKey:base);UserDefaults.standard.set(fields,forKey:base+".remote")
    }
    override func tableView(_ tableView:UITableView,didSelectRowAt indexPath:IndexPath){
        tableView.deselectRow(at:indexPath,animated:true)
        guard !store.isPrivacySpaceUnlocked, rows.indices.contains(indexPath.row) else { return }
        if user == nil && indexPath.row == 1 {
            navigationController?.pushViewController(CloudTVRecordsPanel(owner:CloudTVLibrary.scheduleOwner,store:store),animated:true)
            return
        }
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
        guard let owner = CloudTVScope.shared.owner else { return }
        switch rows[indexPath.row] {
        case "刷新网站线路与设置":perform{try await self.synchronization()}
        case "输入电视配对码":
            let p=UIAlertController(title:"电视配对码",message:"在同一账号的 Android TV 上生成配对码。",preferredStyle:.alert)
            p.addTextField{$0.placeholder="配对码";$0.autocapitalizationType = .allCharacters}
            p.addAction(UIAlertAction(title:"取消",style:.cancel));p.addAction(UIAlertAction(title:"配对",style:.default){[weak self] _ in
                guard let self else{return};let code=p.textFields?.first?.text ?? "";self.perform{try await self.account.pair(code:code);return "请在电视上确认"}
            });present(p,animated:true)
        case "处理设置冲突":
            let q=UIAlertController(title:"选择同步方向", message:"采用服务器会替换尚未上传的本机偏好。取消不会修改任何一方。", preferredStyle:.alert)
            q.addAction(UIAlertAction(title:"取消",style:.cancel))
            q.addAction(UIAlertAction(title:"保留本机改动",style:.default){[weak self] _ in guard let self else{return};self.perform{try await self.synchronization(1)}})
            q.addAction(UIAlertAction(title:"采用服务器",style:.destructive){[weak self] _ in guard let self else{return};self.perform{try await self.synchronization(2)}})
            present(q,animated:true)
        case "退出账号":
            confirm("退出当前账号？", "网站线路将隐藏，待同步的记录仅在重新登录同一账号后继续。") {
                self.perform { await self.account.logout(); return "已退出，手工资源和本机授权未变。" }
            }
        case "线路评分与搜索统计":
            navigationController?.pushViewController(CloudTVRoutePanel(store:store), animated:true)
        case "记录与同步":
            navigationController?.pushViewController(CloudTVRecordsPanel(owner:owner,store:store), animated: true)
        case "账号设备":
            perform {
                let devices = try await self.account.registeredDevices()
                let current = await self.account.deviceId
                guard await self.account.owner == owner else { throw CloudTVError.accountChanged }
                self.navigationController?.pushViewController(CloudTVDevicesPanel(devices, current: current, owner: owner), animated: true)
                return "已读取账号设备"
            }
        case "修改密码":
            let form = UIAlertController(title: "修改密码", message: "新密码为 7 至 256 个字符，修改后需重新登录。", preferredStyle: .alert)
            for name in ["当前密码","新密码","重复新密码"] {
                form.addTextField { $0.placeholder = name; $0.isSecureTextEntry = true; $0.autocapitalizationType = .none }
            }
            form.addAction(UIAlertAction(title:"取消", style:.cancel))
            form.addAction(UIAlertAction(title:"确认修改", style:.destructive) { [weak self, weak form] _ in
                guard let self, let inputs = form?.textFields else { return }
                let values = inputs.map { $0.text ?? "" }
                inputs.forEach { $0.text = "" }
                guard !values[0].isEmpty, (7...256).contains(values[1].utf16.count), values[1] == values[2] else {
                    self.note = "请核对两次输入和密码长度。"; self.tableView.reloadData(); return
                }
                self.perform {
                    try await self.account.changePassword(currentPassword: values[0], newPassword: values[1], owner: owner)
                    return "密码已修改，请重新登录。"
                }
            })
            present(form, animated: true)
        case "扫码登录电视":
            QrScannerViewController.present(from: self, title: "扫码登录电视", subtitle: "扫描电视登录码，直连登录时请连接同一局域网") { [weak self] raw in
                guard let self, let raw else { return }
                self.confirm("授权这台电视登录？", "只会批准当前网站的有效登录码。") {
                    self.perform {
                        do { try await self.account.approveTV(raw, owner: owner) }
                        catch CloudTVError.offline { return "无法连接电视，请检查本地网络权限、局域网和登录码。" }
                        catch CloudTVError.invalid { return "登录码无效，请确认电视使用同一网站并刷新登录码。" }
                        return "已授权，请在电视上查看登录结果。"
                    }
                }
            }
        default: break
        }
    }

    private func confirm(_ title: String, _ message: String, action: @escaping () -> Void) {
        let dialog = UIAlertController(title: title, message: message, preferredStyle: .alert)
        dialog.addAction(UIAlertAction(title: "取消", style: .cancel))
        dialog.addAction(UIAlertAction(title: "确认", style: .default) { _ in action() })
        present(dialog, animated: true)
    }
}

private final class CloudTVDevicesPanel: UITableViewController {
    private var devices: [CloudTVDevice]
    private let current: String?
    private let owner: String

    init(_ devices: [CloudTVDevice], current: String?, owner: String) {
        self.devices = devices.sorted { $0.last_seen > $1.last_seen }
        self.current = current
        self.owner = owner
        super.init(style: .insetGrouped)
        title = "账号设备"
    }
    required init?(coder: NSCoder) { return nil }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { devices.count }
    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let row = devices[path.row]
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        let names = ["ios_phone":"iPhone", "ios_pad":"iPad", "android_tv":"Android TV", "android_phone":"Android 手机", "android_pad":"Android 平板"]
        let status = row.revoked != 0 ? "已撤销" : (row.id == current ? "本机" : "已授权")
        cell.textLabel?.text = (names[row.kind] ?? row.kind) + " · " + status
        cell.detailTextLabel?.text = DateFormatter.localizedString(from: Date(timeIntervalSince1970: Double(row.last_seen) / 1000), dateStyle: .medium, timeStyle: .short)
        cell.isUserInteractionEnabled = current != nil && row.id != current && row.revoked == 0
        if cell.isUserInteractionEnabled { cell.accessoryType = .disclosureIndicator }
        return cell
    }
    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at: path, animated: true)
        let id = devices[path.row].id
        let dialog = UIAlertController(title: "撤销此设备？", message: "设备会话和配对将失效。", preferredStyle: .alert)
        dialog.addAction(UIAlertAction(title: "取消", style: .cancel))
        dialog.addAction(UIAlertAction(title: "撤销", style: .destructive) { [weak self] _ in
            guard let self else { return }
            Task {
                do {
                    try await CloudTVAccount.shared.revoke(id, owner: self.owner)
                    let rows = try await CloudTVAccount.shared.registeredDevices()
                    guard CloudTVScope.shared.owner == self.owner else { return }
                    self.devices = rows.sorted { $0.last_seen > $1.last_seen }
                    self.tableView.reloadData()
                } catch { self.navigationItem.prompt = "操作未确认，请重新读取设备列表。" }
            }
        })
        present(dialog, animated: true)
    }
}
