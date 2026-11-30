/*
 * 內容腳本（DFD 1.0 偵測同意情境、3.0 顯示卡片、4.0 記錄同意）
 *
 * 1. 找出頁面上的「我同意／我已閱讀」勾選框，旁邊加上「10 秒看懂」按鈕
 * 2. 使用者勾選或點按鈕時，讀取勾選文字裡的條款連結，送到後端分析，顯示十秒卡片
 * 3. 使用者按下送出時，自動記錄這次同意，並顯示可以「復原」的小提示
 *
 * 只讀取條款文字，不讀取頁面上的表單內容（姓名、電話等）。
 */
(() => {
  if (window.__consentTenSeconds) return;
  window.__consentTenSeconds = true;

  const CONSENT_RE = /同意|已閱讀|已詳閱|閱讀並|已了解|已瞭解|明確了解|agree|accept|consent/i;
  const DOC_RE = /條款|政策|約定|注意事項|聲明|規約|須知|權益事項|terms|policy|agreement|notice/i;
  const COMMIT_RE = /送出|提交|下一步|確認|付款|結帳|購買|訂購|註冊|申請|立即|繼續|submit|continue|next|pay|sign ?up|register|checkout/i;
  const SKIP_SELECTOR = "script,style,noscript,nav,header,footer,form,input,select,textarea,button,svg,iframe";
  const BLOCK = new Set(["P", "DIV", "LI", "H1", "H2", "H3", "H4", "H5", "H6", "TR", "BR", "SECTION",
    "ARTICLE", "TABLE", "UL", "OL", "DD", "DT", "BLOCKQUOTE"]);
  const MAX_DOCS = 5;

  const tracked = new Map(); // checkbox → 狀態
  let panelHost = null;
  let toastHost = null;

  // ---------- 與背景服務溝通 ----------

  async function send(type, payload = {}) {
    const resp = await chrome.runtime.sendMessage({ type, ...payload });
    if (!resp || !resp.ok) throw new Error((resp && resp.error) || "擴充功能沒有回應");
    return resp.data;
  }

  // ---------- 偵測同意勾選框 ----------

  function consentContainer(cb) {
    if (cb.id) {
      const label = document.querySelector(`label[for="${CSS.escape(cb.id)}"]`);
      if (label) return label;
    }
    const wrap = cb.closest("label");
    if (wrap) return wrap;
    let node = cb.parentElement;
    for (let i = 0; node && i < 3; i++, node = node.parentElement) {
      if (node.tagName === "FORM" || node === document.body) break;
      const text = (node.innerText || "").trim();
      if (text.length > 8) return text.length < 400 ? node : null;
    }
    return null;
  }

  function scan() {
    for (const cb of document.querySelectorAll('input[type="checkbox"]')) {
      if (tracked.has(cb)) continue;
      const container = consentContainer(cb);
      if (!container) continue;
      const text = (container.innerText || "").replace(/\s+/g, " ").trim();
      if (!CONSENT_RE.test(text)) continue;
      if (!DOC_RE.test(text) && !container.querySelector("a[href]")) continue;
      track(cb, container, text);
    }
  }

  function track(cb, container, consentText) {
    const state = { cb, container, consentText, analysis: null, result: null, docTexts: {}, recorded: false, autoOpened: false };
    tracked.set(cb, state);

    const pill = document.createElement("button");
    pill.type = "button";
    pill.textContent = "10 秒看懂";
    pill.dataset.consentTenSeconds = "pill";
    pill.setAttribute("aria-label", "用 10 秒看懂這個勾選的內容");
    pill.style.cssText = "margin-left:6px;font:12px/1.6 -apple-system,'PingFang TC','Microsoft JhengHei',sans-serif;" +
      "padding:1px 9px;border-radius:999px;border:1px solid #0969da;background:#fff;color:#0969da;cursor:pointer;vertical-align:middle;";
    pill.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopPropagation();
      openPanel(state);
    });
    if (container.tagName === "LABEL") container.insertAdjacentElement("afterend", pill);
    else container.appendChild(pill);

    // 第一次勾選時自動顯示卡片（不擋住勾選本身）
    cb.addEventListener("change", () => {
      if (cb.checked && !state.autoOpened) {
        state.autoOpened = true;
        openPanel(state);
      }
    });
  }

  // ---------- 讀取條款 ----------

  function linksOf(state) {
    const seen = new Set();
    const out = [];
    for (const a of state.container.querySelectorAll("a[href]")) {
      const raw = a.getAttribute("href") || "";
      if (/^(javascript:|mailto:|tel:)/i.test(raw) && !a.getAttribute("aria-controls") && !a.dataset.target && !a.dataset.bsTarget) continue;
      const key = a.href;
      if (seen.has(key)) continue;
      seen.add(key);
      out.push(a);
      if (out.length >= MAX_DOCS) break;
    }
    return out;
  }

  function blockText(root) {
    let out = "";
    const walk = (node) => {
      if (node.nodeType === Node.TEXT_NODE) {
        out += node.nodeValue;
        return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) return;
      if (node.matches(SKIP_SELECTOR)) return;
      const block = BLOCK.has(node.tagName);
      if (block) out += "\n";
      for (const child of node.childNodes) walk(child);
      if (block) out += "\n";
    };
    walk(root);
    return out.replace(/\n{2,}/g, "\n").trim();
  }

  function extractFromHtml(html) {
    const doc = new DOMParser().parseFromString(html, "text/html");
    const root = doc.querySelector("main, article, [role=main]") || doc.body;
    const h1 = doc.querySelector("h1");
    return { title: (doc.title || (h1 && h1.textContent) || "").trim(), text: root ? blockText(root) : "" };
  }

  async function loadDocument(a) {
    const raw = a.getAttribute("href") || "";
    const linkTitle = (a.textContent || "").trim();
    // 同一頁的彈出視窗或錨點
    const targetId = a.getAttribute("aria-controls") || (a.dataset.bsTarget || a.dataset.target || "").replace(/^#/, "") ||
      (raw.startsWith("#") ? raw.slice(1) : "");
    if (targetId) {
      const el = document.getElementById(targetId);
      if (el) {
        return { url: `${location.href.split("#")[0]}#${targetId}`, title: linkTitle, text: blockText(el) };
      }
    }
    const res = await send("FETCH_DOC", { url: a.href });
    if (!res.ok) return { url: a.href, title: linkTitle, error: res.error };
    const { title, text } = extractFromHtml(res.html);
    return { url: a.href, title: title || linkTitle, text };
  }

  function analyze(state) {
    if (state.analysis) return state.analysis;
    state.analysis = (async () => {
      const links = linksOf(state);
      if (!links.length) {
        return { requirement: "unknown", documents: [], error: "這個勾選沒有連結到條款文件，請直接閱讀頁面上的說明。" };
      }
      const docs = [];
      for (const a of links) docs.push(await loadDocument(a)); // 一份一份讀，不同時發出大量請求
      for (const d of docs) if (d.text) state.docTexts[d.url] = d.text;
      const ok = docs.filter((d) => !d.error);
      const result = await send("API", {
        path: "/api/analyze",
        method: "POST",
        body: {
          page_url: location.href.split("#")[0],
          consent_text: state.consentText.slice(0, 500),
          dom_required: state.cb.required || null,
          documents: ok.map(({ url, title, text }) => ({ url, title, text: text.slice(0, 200000) })),
        },
      });
      // 讀取失敗的文件也列出來，提醒使用者自己看
      const byUrl = new Map(result.documents.map((d) => [d.url, d]));
      result.documents = docs.map((d) => byUrl.get(d.url) || d);
      result.overview = { ...(result.overview || {}), document_count: docs.length };
      state.result = result;
      return result;
    })().catch((err) => {
      state.analysis = null;
      return { error: `分析失敗：${err.message}。請確認後端伺服器已啟動，並在擴充功能設定中填入正確的網址。` };
    });
    return state.analysis;
  }

  // 卡片上的引文是正規化後的文字；為了顯示與「在原文中查看」，對回原文的寫法
  function originalQuote(state, url, quote) {
    const orig = state.docTexts[url];
    if (!orig || !quote) return quote;
    const map = [];
    let chars = "";
    for (let i = 0; i < orig.length; i++) {
      for (const c of orig[i].normalize("NFKC").replace(/\s+/g, "")) {
        chars += c;
        map.push(i);
      }
    }
    const target = quote.normalize("NFKC").replace(/\s+/g, "");
    const pos = chars.indexOf(target);
    if (pos < 0) return quote;
    return orig.slice(map[pos], map[pos + target.length - 1] + 1).replace(/\s+/g, " ");
  }

  // ---------- 十秒卡片 ----------

  function ensurePanel() {
    if (panelHost && document.documentElement.contains(panelHost)) return panelHost.shadowRoot;
    panelHost = document.createElement("div");
    panelHost.style.cssText = "position:fixed;top:16px;right:16px;z-index:2147483646;";
    panelHost.attachShadow({ mode: "open" });
    document.documentElement.appendChild(panelHost);
    return panelHost.shadowRoot;
  }

  function closePanel() {
    if (panelHost) panelHost.remove();
    panelHost = null;
  }

  async function openPanel(state) {
    const root = ensurePanel();
    const handlers = {
      onClose: closePanel,
      onConfirm: async (id) => send("API", { path: `/api/results/${id}/confirm`, method: "POST",
        body: { device_id: await send("GET_DEVICE_ID") } }),
      onReport: async (id, message) => send("API", { path: `/api/results/${id}/report`, method: "POST",
        body: { device_id: await send("GET_DEVICE_ID"), message } }),
      originalQuote: (url, quote) => originalQuote(state, url, quote),
    };
    const count = Math.max(1, linksOf(state).length);
    ConsentCard.renderCard(root, { loading: `正在讀取 ${count} 份條款…` }, handlers);
    const result = await analyze(state);
    if (panelHost && panelHost.shadowRoot === root) ConsentCard.renderCard(root, result, handlers);
  }

  // ---------- 記錄同意 ----------

  function summarize(result) {
    return (result.documents || []).map((d) => {
      if (d.error) return { url: d.url, title: d.title, error: d.error };
      const fields = d.fields || [];
      const pick = (key) => fields.find((f) => f.key === key);
      const partners = pick("partners");
      const withdraw = pick("withdraw_method");
      return {
        url: d.url,
        title: d.title,
        doc_type: d.doc_type,
        doc_type_name: d.doc_type_name,
        content_hash: d.content_hash,
        analyzed_at: d.analyzed_at,
        summary: fields.map((f) => ({ label: f.label, text: ConsentCard.answerText(f), confidence: f.confidence_label })),
        partner_count: partners && partners.status === "value" ? (partners.count || 0) : 0,
        withdraw_method: withdraw && withdraw.status === "value" ? withdraw.value : null,
      };
    });
  }

  // 設定先讀進記憶體：按下送出後頁面可能馬上跳轉，記錄時不能再等非同步讀取
  let cachedSettings = { recordMode: "auto", disabledSites: [] };
  send("GET_SETTINGS").then((s) => { cachedSettings = s; }).catch(() => {});
  chrome.storage.onChanged.addListener((changes) => {
    if (changes.settings) cachedSettings = { ...cachedSettings, ...changes.settings.newValue };
  });

  async function record(state, certain) {
    if (state.recorded) return;
    const settings = cachedSettings;
    if (settings.recordMode === "off" || (settings.disabledSites || []).includes(location.hostname)) return;
    state.recorded = true;

    const result = state.result;
    const rec = {
      id: crypto.randomUUID(),
      site: location.hostname,
      page_url: location.href.split("#")[0],
      page_title: document.title,
      consent_text: state.consentText.slice(0, 300),
      requirement: result ? result.requirement : "unknown",
      requirement_reason: result ? result.requirement_reason : "",
      recorded_at: new Date().toISOString(),
      // 自動模式且確定送出 → 直接算確認；詢問模式或不確定 → 先標為未確認
      status: settings.recordMode === "auto" && certain ? "confirmed" : "unconfirmed",
      source: settings.recordMode,
      documents: result ? summarize(result) : linksOf(state).map((a) => ({ url: a.href, title: a.textContent.trim() })),
      partner_count: result && result.overview ? result.overview.partner_count || 0 : 0,
      groups: result && result.overview ? result.overview.groups || [] : [],
      note: result ? "" : "記錄時尚未完成分析",
    };
    // 先送出紀錄，再顯示提示：送出表單後頁面可能立刻跳轉
    const saved = await send("ADD_RECORD", { record: rec });
    showToast(saved, settings.recordMode);
  }

  function onCommit(scope, certain) {
    for (const state of tracked.values()) {
      if (state.cb.checked && !state.recorded && (scope === document || scope.contains(state.cb))) {
        record(state, certain);
      }
    }
  }

  document.addEventListener("submit", (e) => onCommit(e.target, true), true);
  document.addEventListener("click", (e) => {
    const btn = e.target.closest && e.target.closest('button, input[type="submit"], input[type="button"], a[role="button"]');
    if (!btn || btn.dataset.consentTenSeconds) return;
    if (btn.type === "submit" && btn.form) return; // 交給 submit 事件處理
    const text = (btn.innerText || btn.value || "").trim();
    if (text && text.length < 20 && COMMIT_RE.test(text)) onCommit(btn.form || document, false);
  }, true);

  // ---------- 可以復原的提示 ----------

  function showToast(rec, mode) {
    if (toastHost) toastHost.remove();
    toastHost = document.createElement("div");
    toastHost.style.cssText = "position:fixed;left:16px;bottom:16px;z-index:2147483647;";
    const root = toastHost.attachShadow({ mode: "open" });
    const docNames = (rec.documents || []).map((d) => d.title).filter(Boolean).join("、");
    const ask = mode === "ask";
    root.innerHTML = `<style>
      .t{font:13px/1.5 -apple-system,'PingFang TC','Microsoft JhengHei',sans-serif;background:#1f2328;color:#fff;
        border-radius:10px;padding:10px 12px;display:flex;gap:10px;align-items:center;max-width:460px;box-shadow:0 6px 20px rgba(0,0,0,.25)}
      .m{flex:1} .m small{display:block;color:#afb8c1}
      button{font:inherit;background:none;border:1px solid #57606a;color:#fff;border-radius:6px;padding:2px 10px;cursor:pointer}
      button.p{background:#2da44e;border-color:#2da44e}
    </style><div class="t" role="status"><div class="m"></div></div>`;
    const msg = root.querySelector(".m");
    msg.textContent = ask ? `要保留這筆同意紀錄嗎？（${rec.site}）` : `已記錄同意：${rec.site}`;
    const small = document.createElement("small");
    small.textContent = docNames || rec.consent_text.slice(0, 40);
    msg.appendChild(small);
    const box = root.querySelector(".t");
    const addBtn = (label, primary, fn) => {
      const b = document.createElement("button");
      b.textContent = label;
      if (primary) b.className = "p";
      b.addEventListener("click", fn);
      box.appendChild(b);
    };
    const close = () => { if (toastHost) toastHost.remove(); toastHost = null; };
    if (ask) {
      addBtn("保留", true, async () => { await send("UPDATE_RECORD", { id: rec.id, patch: { status: "confirmed" } }); close(); });
      addBtn("刪除", false, async () => { await send("DELETE_RECORD", { id: rec.id }); close(); });
    } else {
      addBtn("復原", false, async () => { await send("DELETE_RECORD", { id: rec.id }); close(); });
    }
    document.documentElement.appendChild(toastHost);
    setTimeout(close, ask ? 12000 : 6000);
  }

  // ---------- 啟動 ----------

  scan();
  let timer = null;
  new MutationObserver(() => {
    clearTimeout(timer);
    timer = setTimeout(scan, 500);
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
