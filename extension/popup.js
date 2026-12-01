/* 「我的同意紀錄」：查詢、確認、追蹤撤回、手動補記、設定。 */

const STATUS = {
  confirmed: "已同意",
  unconfirmed: "未確認",
  withdraw_requested: "已申請撤回",
  withdrawn: "已撤回",
};
const REQ = { optional: "選擇性同意", required: "必要同意", unknown: "未說明是否可不勾" };

let records = [];
let filter = "all";

async function send(type, payload = {}) {
  const resp = await chrome.runtime.sendMessage({ type, ...payload });
  if (!resp || !resp.ok) throw new Error((resp && resp.error) || "擴充功能沒有回應");
  return resp.data;
}

function h(tag, attrs = {}, children = []) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") node.className = v;
    else if (k === "text") node.textContent = v;
    else if (k.startsWith("on")) node.addEventListener(k.slice(2), v);
    else node.setAttribute(k, v);
  }
  for (const c of [].concat(children)) if (c) node.append(c);
  return node;
}

function isChanged(r) {
  return (r.documents || []).some((d) => d.change);
}

// ---------- 總覽 ----------

function renderOverview() {
  const active = records.filter((r) => r.status !== "withdrawn");
  const optional = active.filter((r) => r.requirement === "optional").length;
  const partners = active.reduce((n, r) => n + (r.partner_count || 0), 0);
  const changed = records.filter(isChanged).length;
  const box = document.getElementById("overview");
  box.replaceChildren(
    h("div", {}, [h("strong", { text: `${active.length}` }), " 筆有效的同意"]),
    h("div", { text: `其中 ${optional} 筆是選擇性同意（可以撤回）` }),
    partners ? h("div", { text: `共同行銷的分享對象合計約 ${partners} 家公司` }) : "",
    changed ? h("div", { text: `${changed} 筆同意的條款已經改版` }) : ""
  );
}

// ---------- 紀錄清單 ----------

function renderRecords() {
  const list = document.getElementById("records");
  const shown = records.filter((r) => {
    if (filter === "optional") return r.requirement === "optional";
    if (filter === "changed") return isChanged(r);
    if (filter === "unconfirmed") return r.status === "unconfirmed";
    return true;
  });
  list.replaceChildren(...shown.map(renderRecord));
  document.getElementById("empty").hidden = records.length > 0;
  renderOverview();
}

function renderRecord(r) {
  const date = new Date(r.recorded_at).toLocaleDateString("zh-TW");
  const li = h("li", { class: "rec" });
  li.append(
    h("div", { class: "rec-head" }, [h("span", { class: "site", text: r.site }), h("span", { class: "date", text: date })]),
    h("div", { class: "consent", text: r.consent_text })
  );
  li.append(h("div", { class: "tags" }, [
    h("span", { class: `tag ${r.requirement}`,
      text: (r.requirement_inferred && r.requirement !== "unknown" ? "推測：" : "") + (REQ[r.requirement] || REQ.unknown) }),
    h("span", { class: `tag status-${r.status}`, text: STATUS[r.status] || r.status }),
    r.source === "manual" ? h("span", { class: "tag", text: "手動補記" }) : "",
    r.partner_count ? h("span", { class: "tag", text: `分享給 ${r.partner_count} 家公司` }) : "",
  ]));

  for (const d of r.documents || []) {
    if (d.change) {
      const fields = (d.change.changed_fields || []).map((c) => `${c.label}：${c.before || "—"} → ${c.after || "—"}`).join("；");
      li.append(h("div", { class: "change", text: `「${d.title || "條款"}」已改版${fields ? `：${fields}` : "（重點欄位未變）"}` }));
    }
  }
  const withdraw = (r.documents || []).map((d) => d.withdraw_method).find(Boolean) || r.withdraw_method;
  if (withdraw && r.status !== "withdrawn") li.append(h("div", { class: "withdraw", text: `撤回方式：${withdraw}` }));

  const docs = (r.documents || []).filter((d) => d.summary || d.error);
  if (docs.length) {
    const det = h("details", {}, [h("summary", { text: `當時同意的 ${docs.length} 份文件重點` })]);
    for (const d of docs) {
      const box = h("div", { class: "doc" }, [h("div", { class: "doc-title", text: `${d.title || d.url}${d.analyzed_at ? `（${d.analyzed_at} 版本）` : ""}` })]);
      if (d.error) box.append(h("div", { text: d.error }));
      const dl = h("dl");
      for (const s of d.summary || []) dl.append(h("dt", { text: s.label }), h("dd", { text: s.text }));
      box.append(dl);
      if (d.url && /^https?:/.test(d.url)) box.append(h("a", { href: d.url, target: "_blank", text: "開啟原文" }));
      det.append(box);
    }
    li.append(det);
  }

  const actions = h("div", { class: "actions" });
  const set = (patch) => async () => { await send("UPDATE_RECORD", { id: r.id, patch }); await load(); };
  if (r.status === "unconfirmed") actions.append(h("button", { text: "確認這筆紀錄", onclick: set({ status: "confirmed" }) }));
  if (r.status === "confirmed" && r.requirement !== "required") {
    actions.append(h("button", { text: "標記為已申請撤回", onclick: set({ status: "withdraw_requested" }) }));
  }
  if (r.status === "withdraw_requested") actions.append(h("button", { text: "標記為已撤回", onclick: set({ status: "withdrawn" }) }));
  if (isChanged(r)) {
    actions.append(h("button", { text: "我知道了", onclick: async () => {
      const documents = r.documents.map((d) => (d.change ? { ...d, change: { ...d.change, seen: true } } : d));
      await send("UPDATE_RECORD", { id: r.id, patch: { documents } });
      await load();
    } }));
  }
  actions.append(h("button", { class: "danger", text: "刪除", onclick: async () => {
    if (confirm("確定刪除這筆紀錄？刪除後無法復原。")) { await send("DELETE_RECORD", { id: r.id }); await load(); }
  } }));
  li.append(actions);
  return li;
}

async function load() {
  records = await send("GET_RECORDS");
  renderRecords();
}

// ---------- 分頁與篩選 ----------

document.querySelectorAll("nav button").forEach((btn) =>
  btn.addEventListener("click", () => {
    document.querySelectorAll("nav button").forEach((b) => b.setAttribute("aria-selected", String(b === btn)));
    for (const s of document.querySelectorAll("section")) s.hidden = s.id !== `tab-${btn.dataset.tab}`;
  })
);

document.querySelectorAll(".filters button").forEach((btn) =>
  btn.addEventListener("click", () => {
    filter = btn.dataset.filter;
    document.querySelectorAll(".filters button").forEach((b) => b.classList.toggle("on", b === btn));
    renderRecords();
  })
);

document.getElementById("check-now").addEventListener("click", async (e) => {
  e.target.textContent = "檢查中…";
  try {
    records = await send("CHECK_VERSIONS");
    renderRecords();
    e.target.textContent = "檢查完成";
  } catch (err) {
    e.target.textContent = `檢查失敗：${err.message}`;
  }
});

// ---------- 手動新增 ----------

document.getElementById("add-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const f = new FormData(e.target);
  const date = f.get("date") ? new Date(f.get("date")) : new Date();
  await send("ADD_RECORD", { record: {
    id: crypto.randomUUID(),
    site: f.get("site"),
    page_url: "",
    consent_text: f.get("consent_text"),
    requirement: f.get("requirement"),
    requirement_reason: "使用者手動補記",
    recorded_at: date.toISOString(),
    status: "confirmed",
    source: "manual",
    withdraw_method: f.get("withdraw") || null,
    documents: [],
    partner_count: 0,
  } });
  e.target.reset();
  document.querySelector('nav button[data-tab="records"]').click();
  await load();
});

// ---------- 設定 ----------

async function loadSettings() {
  const s = await send("GET_SETTINGS");
  const form = document.getElementById("settings-form");
  form.recordMode.value = s.recordMode;
  form.disabledSites.value = (s.disabledSites || []).join("\n");
  form.serverUrl.value = s.serverUrl;
  form.syncEnabled.checked = !!s.syncEnabled;
}

document.getElementById("settings-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.target;
  await send("SAVE_SETTINGS", { settings: {
    recordMode: form.recordMode.value,
    disabledSites: form.disabledSites.value.split(/\s+/).map((s) => s.trim()).filter(Boolean),
    serverUrl: form.serverUrl.value.trim(),
    syncEnabled: form.syncEnabled.checked,
  } });
  const saved = document.getElementById("saved");
  saved.hidden = false;
  setTimeout(() => (saved.hidden = true), 1500);
});

document.getElementById("clear-server").addEventListener("click", async (e) => {
  try {
    await send("CLEAR_SERVER_COPY");
    e.target.textContent = "已刪除伺服器上的副本";
  } catch (err) {
    e.target.textContent = `刪除失敗：${err.message}`;
  }
});

document.getElementById("export").addEventListener("click", () => {
  const blob = new Blob([JSON.stringify(records, null, 2)], { type: "application/json" });
  const a = h("a", { href: URL.createObjectURL(blob), download: "consent-records.json" });
  a.click();
});

load();
loadSettings();
