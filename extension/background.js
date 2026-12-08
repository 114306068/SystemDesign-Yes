/*
 * 背景服務：
 * - 代替頁面讀取條款連結（遵守 robots.txt、不帶 Cookie、不讀 PDF）；
 *   自己讀不到時（例如網站要先發暫時 Cookie）改請後端用全新的空白 Cookie 代讀
 * - 呼叫後端 API
 * - 管理「我的同意紀錄」（預設只存在本機）
 * - 每天檢查使用者同意過的條款是否改版
 */
const DEFAULT_SETTINGS = {
  // 預設連到雲端（Render）；本機開發時到擴充功能的「設定」改成 http://localhost:8000
  serverUrl: "https://consent-ten-seconds-java-i472.onrender.com",
  recordMode: "auto", // auto：自動記錄＋可復原；ask：每次詢問；off：不記錄
  disabledSites: [],
  syncEnabled: false,
};
const UA_NAME = "ConsentTenSeconds";
const robotsCache = new Map();

// ---------- 設定與裝置識別 ----------

// 舊版（Python）雲端後端的網址：設定裡存的是這個時，自動改用新的後端
const OLD_SERVER_URLS = ["https://consent-ten-seconds-i472.onrender.com"];

async function getSettings() {
  const { settings } = await chrome.storage.local.get("settings");
  const merged = { ...DEFAULT_SETTINGS, ...(settings || {}) };
  if (OLD_SERVER_URLS.includes(merged.serverUrl.replace(/\/$/, ""))) {
    merged.serverUrl = DEFAULT_SETTINGS.serverUrl;
  }
  return merged;
}

async function getDeviceId() {
  let { deviceId } = await chrome.storage.local.get("deviceId");
  if (!deviceId) {
    deviceId = crypto.randomUUID();
    await chrome.storage.local.set({ deviceId });
  }
  return deviceId;
}

// ---------- robots.txt ----------

function parseRobots(text) {
  // 只處理適用於所有爬蟲（*）或本工具的規則
  const rules = [];
  let applies = false;
  let lastWasAgent = false;
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.replace(/#.*$/, "").trim();
    if (!line) continue;
    const idx = line.indexOf(":");
    if (idx < 0) continue;
    const key = line.slice(0, idx).trim().toLowerCase();
    const value = line.slice(idx + 1).trim();
    if (key === "user-agent") {
      const match = value === "*" || value.toLowerCase().includes(UA_NAME.toLowerCase());
      applies = lastWasAgent ? applies || match : match;
      lastWasAgent = true;
      continue;
    }
    lastWasAgent = false;
    if (applies && (key === "disallow" || key === "allow") && value) {
      rules.push({ allow: key === "allow", pattern: value });
    }
  }
  return rules;
}

function robotsAllows(rules, path) {
  let best = null;
  for (const r of rules) {
    const re = new RegExp("^" + r.pattern.replace(/[.+?^${}()|[\]\\]/g, "\\$&").replace(/\*/g, ".*").replace(/\\\$$/, "$"));
    if (re.test(path) && (!best || r.pattern.length > best.pattern.length)) best = r;
  }
  return !best || best.allow;
}

async function checkRobots(url) {
  const u = new URL(url);
  const cached = robotsCache.get(u.origin);
  let rules = cached && Date.now() - cached.at < 3600_000 ? cached.rules : null;
  if (!rules) {
    try {
      const resp = await fetch(`${u.origin}/robots.txt`, { credentials: "omit" });
      rules = resp.ok ? parseRobots(await resp.text()) : [];
    } catch {
      rules = [];
    }
    robotsCache.set(u.origin, { at: Date.now(), rules });
  }
  return robotsAllows(rules, u.pathname + u.search);
}

// ---------- 讀取條款連結 ----------

async function fetchDoc(url) {
  if (!/^https?:/.test(url)) return { ok: false, error: "無法讀取這個連結，請直接閱讀原文" };
  if (!(await checkRobots(url))) {
    return { ok: false, error: "此網站不允許自動讀取這份文件，請直接閱讀原文" };
  }
  try {
    // 不帶 Cookie：只讀公開的條款頁，不讀使用者的登入資料
    // 一律向伺服器確認是否有新版本，避免拿到瀏覽器快取的舊條款
    const resp = await fetch(url, { credentials: "omit", redirect: "follow", cache: "no-cache" });
    const type = resp.headers.get("content-type") || "";
    if (type.includes("pdf")) return { ok: false, error: "PDF 格式的條款目前不支援，請直接閱讀原文" };
    if (!resp.ok) return { ok: false, error: `讀取失敗（HTTP ${resp.status}），請直接閱讀原文` };
    return { ok: true, html: await resp.text(), finalUrl: resp.url };
  } catch {
    // 連線本身失敗（例如網站要先發暫時 Cookie 再轉址回同一頁，不帶 Cookie 會一直轉址）：
    // 改請後端代讀。後端用全新的空白 Cookie 讀，不會用到使用者的登入資料
    return fetchViaServer(url);
  }
}

async function fetchViaServer(url) {
  try {
    const data = await api("/api/fetch", "POST", { url });
    return { ok: true, html: data.html, finalUrl: data.final_url || url };
  } catch (err) {
    const detail = String((err && err.message) || "").replace(/^無法讀取原網址：.*$/, "");
    return { ok: false, error: detail ? `${detail}，請直接閱讀原文` : "讀取失敗，請直接閱讀原文" };
  }
}

// ---------- 後端 API ----------

async function api(path, method = "GET", body) {
  const { serverUrl } = await getSettings();
  const headers = { "Content-Type": "application/json", "X-Device-Id": await getDeviceId() };
  const resp = await fetch(serverUrl.replace(/\/$/, "") + path, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const data = await resp.json().catch(() => ({}));
  if (!resp.ok) throw new Error(data.detail || `伺服器錯誤（${resp.status}）`);
  return data;
}

// ---------- 同意紀錄 ----------

async function getRecords() {
  const { records } = await chrome.storage.local.get("records");
  return records || [];
}

async function saveRecords(records) {
  await chrome.storage.local.set({ records });
  await updateBadge(records);
  const settings = await getSettings();
  if (settings.syncEnabled) {
    api("/api/consents", "PUT", { records }).catch(() => {});
  }
}

async function updateBadge(records) {
  const changed = records.filter((r) => (r.documents || []).some((d) => d.change && !d.change.seen)).length;
  await chrome.action.setBadgeText({ text: changed ? String(changed) : "" });
  await chrome.action.setBadgeBackgroundColor({ color: "#bf8700" });
}

async function addRecord(record) {
  const records = await getRecords();
  // 十分鐘內同一網站、同一段同意文字只記一次
  const dup = records.find((r) => r.site === record.site && r.consent_text === record.consent_text &&
    Date.now() - new Date(r.recorded_at).getTime() < 10 * 60_000);
  if (dup) return dup;
  records.unshift(record);
  await saveRecords(records);
  return record;
}

async function updateRecord(id, patch) {
  const records = await getRecords();
  const rec = records.find((r) => r.id === id);
  if (rec) Object.assign(rec, patch);
  await saveRecords(records);
  return rec;
}

async function deleteRecord(id) {
  const records = (await getRecords()).filter((r) => r.id !== id);
  await saveRecords(records);
}

// ---------- 條款改版檢查（每天一次） ----------

async function checkVersions() {
  const records = await getRecords();
  const items = [];
  for (const r of records) {
    if (r.status === "withdrawn") continue;
    for (const d of r.documents || []) {
      if (d.url && d.content_hash && /^https?:/.test(d.url)) items.push({ url: d.url, content_hash: d.content_hash });
    }
  }
  if (!items.length) return;
  let result;
  try {
    result = await api("/api/versions/check", "POST", { items });
  } catch {
    return;
  }
  const byKey = new Map(result.items.map((i) => [`${i.url}|${i.content_hash}`, i]));
  for (const r of records) {
    for (const d of r.documents || []) {
      const info = byKey.get(`${d.url}|${d.content_hash}`);
      if (info && info.known && !info.current && !d.change) {
        d.change = {
          detected_at: new Date().toISOString(),
          current_hash: info.current_hash,
          changed_fields: (info.changes && info.changes.changed_fields) || [],
          seen: false,
        };
      }
    }
  }
  await saveRecords(records);
}

chrome.runtime.onInstalled.addListener(() => {
  chrome.alarms.create("check-versions", { periodInMinutes: 24 * 60, delayInMinutes: 1 });
});
chrome.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name === "check-versions") checkVersions();
});

// ---------- 訊息處理 ----------

const handlers = {
  FETCH_DOC: ({ url }) => fetchDoc(url),
  API: ({ path, method, body }) => api(path, method, body),
  GET_SETTINGS: () => getSettings(),
  SAVE_SETTINGS: async ({ settings }) => {
    await chrome.storage.local.set({ settings: { ...(await getSettings()), ...settings } });
    return getSettings();
  },
  GET_DEVICE_ID: () => getDeviceId(),
  GET_RECORDS: () => getRecords(),
  ADD_RECORD: ({ record }) => addRecord(record),
  UPDATE_RECORD: ({ id, patch }) => updateRecord(id, patch),
  DELETE_RECORD: ({ id }) => deleteRecord(id),
  CHECK_VERSIONS: async () => { await checkVersions(); return getRecords(); },
  CLEAR_SERVER_COPY: () => api("/api/consents", "DELETE"),
};

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  const fn = handlers[msg && msg.type];
  if (!fn) return false;
  Promise.resolve(fn(msg))
    .then((data) => sendResponse({ ok: true, data }))
    .catch((err) => sendResponse({ ok: false, error: String(err.message || err) }));
  return true;
});
