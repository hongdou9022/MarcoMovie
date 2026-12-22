import { h, nextTick, onBeforeUnmount, ref, shallowRef } from "vue";
import { decodeBackup, encodeBackup, encryptedBackup } from "./backup-file.js";
import "./backup-page.css";

const categories = {
  feeds: "采集来源", sites: "影视站", customLines: "自定义线路",
  managedLines: "托管线路", lives: "直播源", tags: "标签",
};
const modeOptions = [
  ["merge", "仅添加缺失项", "保留已有配置，跳过匹配项。"],
  ["update", "更新已有项", "用备份覆盖匹配项，同时添加缺失项。"],
];
const errors = {
  invalid_backup: "文件无效或版本不支持，请选择由 CloudTV 导出的备份文件。",
  backup_too_large: "备份过大。普通 JSON 上限为 4 MiB，加密文件上限为 6 MiB。",
  backup_password: "无法解密，请核对备份密码并确认文件完整。",
  backup_conflict: "备份与当前配置存在冲突，请检查重复项后重新预览。",
  backup_changed: "预览后配置已变更，请重新预览再确认。",
  catalog_changed: "当前目录已变更，请重新预览再确认。",
  forbidden: "仅管理员可导入或导出片源配置。",
};
const message = (err, fallback) => errors[err?.message?.split(" ")[0]] || fallback;
const alert = (text, error = false) => text
  ? h("p", { role: error ? "alert" : "status", class: ["alert", error ? "error" : "notice"] }, text) : null;
const action = (text, click, disabled, style = "primary") =>
  h("button", { type: "button", onClick: click, disabled, class: style }, text);
const field = (label, value, onChange, disabled, exporting = false) =>
  h("label", { class: "field" }, [h("span", label), h("input", {
    type: "password", autocomplete: exporting ? "new-password" : "off", required: true,
    value, disabled, placeholder: exporting ? "至少 7 位" : "请输入备份密码",
    onInput: e => onChange(e.target.value),
  })]);
const totals = counts => Object.keys(categories).reduce((total, key) => {
  for (const metric of ["created", "updated", "skipped"]) total[metric] += counts[key][metric];
  return total;
}, {created: 0, updated: 0, skipped: 0});

export const BackupPage = {
  props: { request: Function, reload: Function },
  setup(props) {
    const busy = ref(""), encrypt = ref(true), password = ref(""), confirmation = ref("");
    const exportError = ref(""), exportNotice = ref(""), importError = ref("");
    const picker = ref(null), filename = ref(""), encrypted = ref(false), unlock = ref("");
    const mode = ref("merge"), result = shallowRef(null), resultsPanel = ref(null), date = ref("");
    // Keep backup contents and passwords confined to this page and never persist them.
    let active = true, fileText = "", draft = null;
    const downloads = new Set();
    const detailLimit = ref(50);
    function clearPasswords() { password.value = confirmation.value = ""; }
    function invalidate() {
      draft = null;
      detailLimit.value = 50;
      result.value = null;
      importError.value = date.value = "";
    }
    function clearFile() {
      if (picker.value) picker.value.value = "";
      fileText = filename.value = unlock.value = "";
      encrypted.value = false;
      draft = null;
    }
    onBeforeUnmount(() => {
      active = false;
      clearPasswords(); clearFile(); invalidate();
      downloads.forEach(url => URL.revokeObjectURL(url));
      downloads.clear();
    });

    async function download(event) {
      event.preventDefault();
      if (busy.value) return;
      exportNotice.value = exportError.value = "";
      if (encrypt.value && password.value.length < 7) {
        exportError.value = "请设置至少 7 位的备份密码。";
        return;
      }
      if (encrypt.value && password.value !== confirmation.value) {
        exportError.value = "两次输入的备份密码不一致。";
        return;
      }
      busy.value = "export";
      try {
        const backup = await props.request("admin/backup");
        if (!active) return;
        const text = await encodeBackup(backup, encrypt.value ? password.value : "");
        if (!active) return;
        const blob = new Blob([text], {type: "application/json"});
        const stamp = new Date().toISOString().slice(0,19).replace(/[T:]/g,"-");
        const link = document.createElement("a");
        link.download = "CloudTV-" + stamp + (encrypt.value ? "-encrypted" : "") + ".json";
        link.href = URL.createObjectURL(blob);
        downloads.add(link.href);
        document.body.appendChild(link);
        try { link.click(); } finally { link.remove(); }
        const url = link.href;
        setTimeout(() => { if (downloads.delete(url)) URL.revokeObjectURL(url); }, 30000);
        exportNotice.value = "已开始下载 " + link.download;
      } catch (err) {
        if (active) exportError.value = message(err, "导出失败，请检查网络和登录状态后重试。");
      } finally {
        clearPasswords();
        busy.value = "";
      }
    }

    async function chooseFile(event) {
      const file = event.target.files?.[0];
      if (!file || busy.value) return;
      event.target.value = "";
      invalidate();
      clearFile();
      mode.value = "merge";
      busy.value = "read";
      try {
        if (file.size > 6 * 1024 * 1024) throw Error("backup_too_large");
        const text = new TextDecoder("utf-8", {fatal: true}).decode(await file.arrayBuffer());
        if (!active) return;
        encrypted.value = encryptedBackup(text);
        if (!encrypted.value && file.size > 4 * 1024 * 1024) throw Error("backup_too_large");
        fileText = text;
        filename.value = file.name;
      } catch (err) {
        clearFile();
        if (active) importError.value = message(err, errors.invalid_backup);
      } finally {
        busy.value = "";
      }
    }

    async function preview() {
      if (busy.value || !fileText) return;
      invalidate();
      busy.value = "preview";
      try {
        const backup = await decodeBackup(fileText, unlock.value);
        if (!active) return;
        // Reject unrelated JSON locally before sending anything for validation.
        if (backup.format !== "cloudtv.catalog" || backup.version !== 1 ||
            ![backup.feeds, backup.lines, backup.tags].every(Array.isArray)) {
          throw Error("invalid_backup");
        }
        const response = await props.request("admin/backup/import", "POST", {backup, mode: mode.value});
        if (!active) return;
        draft = backup;
        date.value = new Date(backup.exportedAt).toLocaleString("zh-CN");
        result.value = response;
        await nextTick();
        resultsPanel.value?.scrollIntoView({block: "nearest"});
      } catch (err) {
        if (active) importError.value = message(err, "预览失败，请检查网络和文件后重试。");
      } finally {
        busy.value = "";
      }
    }
    async function apply() {
      if (busy.value || !draft || !result.value?.token || result.value.applied) return;
      busy.value = "apply";
      importError.value = "";
      try {
        const response = await props.request("admin/backup/import", "POST", {
          backup: draft, mode: mode.value, confirm: result.value.token,
        });
        if (!active) return;
        if (!response.applied) throw Error("backup_changed");
        clearFile();
        mode.value = "merge";
        result.value = response;
        try { await props.reload(); }
        catch { if (active) importError.value = "导入已完成，但目录刷新失败。请刷新页面。"; }
      } catch (err) {
        if (!active) return;
        invalidate();
        importError.value = message(err, "未能确认导入结果，请重新预览并核对当前数据。");
      } finally {
        busy.value = "";
      }
    }

    function exportPanel() {
      return h("section", {class: "panel"}, [
        h("div", {class: "panel-head"}, [h("h2", "导出备份"), h("span", {class: "tag"}, "JSON")]),
        h("form", {class: "backup-body", onSubmit: download}, [
          h("p", "包含采集地址与筛选规则、影视站、托管和自定义线路、直播源，以及标签、备注、启用状态和排序。"),
          h("small", "不含用户账号、设备、影视服务密钥、个人设置、收藏和观看记录。"),
          h("label", {class: "backup-encryption"}, [
            h("input", {type:"checkbox", checked: encrypt.value, disabled: !!busy.value,
              onChange: e => {
                encrypt.value = e.target.checked;
                clearPasswords(); exportError.value = exportNotice.value = "";
              }}),
            "使用密码加密",
          ]),
          encrypt.value ? h("div", {class:"form-grid"}, [
            field("备份密码", password.value, v => password.value = v, !!busy.value, true),
            field("确认备份密码", confirmation.value, v => confirmation.value = v, !!busy.value, true),
          ]) : null,
          encrypt.value
            ? h("small", "密码仅在本机使用。请单独保存，遗忘后无法恢复文件。")
            : h("p", {class:"backup-warning"}, "普通 JSON 文件会明文保存采集地址，请妥善保管，避免公开分享。"),
          alert(exportError.value, true), alert(exportNotice.value),
          h("div", {class:"actions-inline"}, [
            h("button", {type:"submit", class:"primary", disabled:!!busy.value}, busy.value === "export" ? "正在导出…" : "导出备份"),
          ]),
        ]),
      ]);
    }
    function previewPanel() {
      const {applied, counts, details = []} = result.value;
      const total = totals(counts);
      const changes = total.created + total.updated;
      const title = applied ? "导入结果" : "导入预览";
      return h("section", {class:"panel backup-results", ref:resultsPanel}, [
        h("div", {class:"panel-head"}, [
          h("h2", title), h("small", "备份时间 " + date.value),
        ]),
        h("div", {class:"backup-body"}, [
          applied ? alert("导入完成。订阅发布后，客户端可刷新网站订阅。")
            : h("p", {role:"status"}, changes ? "请核对以下变更，确认后才会写入。" : "没有可导入的变更，已有配置将保持不变。"),
          h("table", {"aria-label":title}, [
            h("thead", h("tr", ["类别","新增","更新","跳过"].map(text => h("th", {scope:"col"}, text)))),
            h("tbody", Object.entries(categories).map(([key,label]) => h("tr", [
              h("th", {scope:"row"}, label), ...["created","updated","skipped"].map(metric=>h("td", counts[key][metric])),
            ]))),
            h("tfoot", h("tr", [h("th",{scope:"row"},"合计"),h("td",total.created),h("td",total.updated),h("td",total.skipped)])),
          ]),
          details.length ? h("details",{class:"backup-changes"},[
            h("summary", "查看变更明细（" + changes + " 项）"),
            h("ul", details.slice(0, detailLimit.value).map(row=>h("li",[
              h("small", (row.action==="updated" ? "更新" : "新增") + " · " + categories[row.category]),
              h("span", row.previousName && row.previousName!==row.name
                ? row.previousName + " → " + row.name : row.name),
            ]))),
            details.length > detailLimit.value ? action("显示更多",()=>{ detailLimit.value+=50; },false,"quiet") : null,
          ]) : null,
          !applied && total.updated ? h("p",{class:"backup-warning"}, "确认后将更新 " + total.updated + " 项已有配置。建议先导出当前备份。") : null,
          h("div", {class:"actions-inline"}, applied ? [
            action("完成", invalidate, !!busy.value, "quiet"),
          ] : [
            action(busy.value === "apply" ? "正在导入…" : "确认导入", apply, !changes || !!busy.value),
            action("取消导入", () => { clearFile(); invalidate(); }, !!busy.value, "quiet"),
          ]),
        ]),
      ]);
    }
    function importPanel() {
      return h("section", {class:"panel"}, [
        h("div", {class:"panel-head"}, [h("h2", "导入备份"), h("small", "先预览，再确认")]),
        h("div", {class:"backup-body"}, [
          h("label", {class:["backup-picker", {selected:filename.value}]}, [
            h("input", {ref:picker, type:"file", accept:".json,application/json", "aria-label":"选择备份文件",
              onChange:chooseFile, disabled:!!busy.value}),
            h("b", busy.value === "read" ? "正在读取…" : filename.value || "选择备份文件"),
            h("small", filename.value ? (encrypted.value ? "已加密" : "普通 JSON") + " · 点击更换文件" : "普通 JSON 最大 4 MiB，加密备份最大 6 MiB"),
          ]),
          encrypted.value ? field("解密密码", unlock.value, v => {unlock.value = v; invalidate();}, !!busy.value) : null,
          h("fieldset", {class:"backup-modes", disabled:!!busy.value}, [
            h("legend", "导入方式"),
            ...modeOptions.map(([value,label,hint]) => h("label", [
              h("input", {type:"radio", name:"backup-mode", value, checked:mode.value === value,
                onChange:()=>{ mode.value = value; invalidate(); }}),
              h("span", [h("b",label), h("small",hint)]),
            ])),
          ]),
          h("small","仅导入可信文件。保留备份以外的配置，导入时不会请求采集地址。"),
          alert(importError.value, true),
          h("div", {class:"actions-inline"}, [
            action(busy.value === "preview" ? "正在预览…" : "预览导入", preview,
              !!busy.value || !fileText || (encrypted.value && !unlock.value)),
            filename.value ? action("移除文件", ()=>{ clearFile(); invalidate(); }, !!busy.value, "quiet") : null,
          ]),
        ]),
      ]);
    }
    return () => h("div", {class:"backup-page"}, [
      h("div", {class:"backup-actions"}, [exportPanel(), importPanel()]),
      result.value ? previewPanel() : null,
    ]);
  },
};
