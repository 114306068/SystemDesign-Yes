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
  // 「我同意」選項按鈕、按鈕；排除「我不同意」
  const AGREE_RE = /同意|接受|agree|accept/i;
  const REFUSE_RE = /不同意|不接受|拒絕|disagree|decline|reject/i;
  // 按鈕：除了真正的 <button>，很多網站用 div／span 加上 btn、button 樣式做按鈕（例如 class="k-button"）
  const NATIVE_BUTTON = 'button, a, [role="button"], input[type="button"], input[type="submit"]';
  const BUTTON_SELECTOR = NATIVE_BUTTON + ', [class*="btn"], [class*="button"]';
  // 從勾選文字裡抓出文件名稱，例如「服務使用條款」「個人資料蒐集告知條款」
  const DOC_NAME_RE = /([^\s，,。、；;：:「」『』【】()（）]{2,24}?(?:條款|政策|約定書|約定|注意事項|聲明|規約|須知|權益事項|告知事項|同意書))/g;
  const AGREE_START_RE = /^(?:我|本人|申請人)?\s*(?:已閱讀並|已詳閱並)?\s*(?:同意|接受|agree|accept)/i;
  const REFUSE_START_RE = /^(?:我|本人|申請人)?\s*(?:不同意|不接受|拒絕|disagree|decline)/i;
  // 直接寫在頁面上的同意聲明：要提到個資、行銷或提供給他人，才當作需要摘要的內容
  const STATEMENT_RE = /個人資料|個資|基本資料|本人資料|蒐集|處理|利用|第三人|第三方|行銷|揭露|提供/;
  const STATEMENT_MIN = 40;
  const INLINE_MIN = 300; // 「我同意」按鈕附近的文字至少要這麼長，才當作條款全文
  const NAMED_MIN = 150; // 開頭就寫著文件名稱的區塊，門檻可以低一點

  const tracked = new Map(); // checkbox → 狀態
  let panelHost = null;
  let panelState = null; // 卡片目前顯示的是哪一個勾選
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

  // 選項按鈕旁邊的文字（「我同意」或「我不同意」）
  function radioLabelText(rb) {
    if (rb.id) {
      const label = document.querySelector(`label[for="${CSS.escape(rb.id)}"]`);
      if (label) return label.innerText || "";
    }
    const wrap = rb.closest("label");
    if (wrap) return wrap.innerText || "";
    let t = "";
    for (let n = rb.nextSibling; n && t.length < 30; n = n.nextSibling) {
      if (n.nodeType === Node.ELEMENT_NODE && n.matches("input")) break;
      t += n.textContent || "";
    }
    return t;
  }

  // 「○我同意 ○我不同意 共同行銷條款」：往上找到包含條款名稱的那一行
  function radioContainer(rb) {
    let node = rb.parentElement;
    for (let i = 0; node && i < 4; i++, node = node.parentElement) {
      if (node.tagName === "FORM" || node === document.body) break;
      const text = (node.innerText || "").trim();
      if (text.length >= 400) return null;
      if (DOC_RE.test(text)) return node;
    }
    return null;
  }

  // 中文字之間的空格拿掉再比對：網站常把按鈕寫成「同 意」「接 受」；英文字之間的空格保留
  function cjkLabel(text) {
    return (text || "").replace(/\s+/g, " ").trim().replace(/(?<=[\u3400-\u9fff]) (?=[\u3400-\u9fff])/g, "");
  }

  // 「我同意」選項：短的標籤（「同意」）或以同意開頭的長句（「我同意貴行…蒐集本人資料」）
  function radioIsAgree(rb) {
    const label = cjkLabel(radioLabelText(rb));
    if (!label || REFUSE_START_RE.test(label)) return false;
    if (label.length <= 30) return AGREE_RE.test(label) && !REFUSE_RE.test(label);
    return AGREE_START_RE.test(label);
  }

  // 同一組選項按鈕（我同意／我不同意）所在的那一行
  function radioGroupRow(rb) {
    const group = rb.name ? [...document.querySelectorAll(`input[type="radio"][name="${CSS.escape(rb.name)}"]`)] : [rb];
    let node = rb.parentElement;
    while (node && node !== document.body && !group.every((r) => node.contains(r))) node = node.parentElement;
    return node && node !== document.body ? node : rb.parentElement;
  }

  // 緊接在這一行後面的說明文字，直到下一個表單欄位為止（例如「(未勾選則為不同意) 貴行可以將本人資料…」）
  function textAfter(row) {
    let out = "";
    let node = row;
    for (let up = 0; node && node !== document.body && up < 3; up++, node = node.parentElement) {
      for (let sib = node.nextSibling, n = 0; sib && n < 6 && out.length < 5000; sib = sib.nextSibling, n++) {
        if (sib.nodeType === Node.TEXT_NODE) {
          out += sib.nodeValue;
          continue;
        }
        if (sib.nodeType !== Node.ELEMENT_NODE) continue;
        if (sib.matches("input, select, textarea, button") || sib.querySelector("input, select, textarea")) break;
        out += "\n" + blockText(sib);
      }
      if (out.trim().length >= STATEMENT_MIN) break;
    }
    return out.replace(/[ \t]+/g, " ").trim();
  }

  // 同意的內容直接寫在頁面上、沒有另外的條款文件時，把這段聲明本身當作要分析的文件
  function inlineStatement(cb) {
    let row;
    let own;
    if (cb.type === "radio") {
      row = radioGroupRow(cb);
      own = radioLabelText(cb);
    } else {
      row = cb.closest("label") || cb.parentElement;
      own = row.innerText || "";
    }
    if (!row || (row.innerText || "").length > 800) return null;
    own = own.replace(/\s+/g, " ").trim();
    if (own.length >= STATEMENT_MIN && STATEMENT_RE.test(own)) return { row, text: own };
    const after = textAfter(row);
    if (after.length >= STATEMENT_MIN && STATEMENT_RE.test(after)) return { row, text: after.slice(0, 5000) };
    return null;
  }

  function scan() {
    for (const cb of document.querySelectorAll('input[type="checkbox"], input[type="radio"]')) {
      if (tracked.has(cb)) continue;
      if (cb.type === "radio" && !radioIsAgree(cb)) continue;
      const container = cb.type === "radio" ? radioContainer(cb) : consentContainer(cb);
      if (container) {
        const text = (container.innerText || "").replace(/\s+/g, " ").trim();
        if (CONSENT_RE.test(text) && (DOC_RE.test(text) || container.querySelector("a[href]"))) {
          track(cb, container, text);
          continue;
        }
      }
      // 沒有提到條款文件：看看同意的內容是不是直接寫在旁邊
      const st = inlineStatement(cb);
      if (!st) continue;
      const rowText = (st.row.innerText || "").replace(/\s+/g, " ").trim();
      if (cb.type !== "radio" && !CONSENT_RE.test(rowText)) continue;
      track(cb, st.row, (rowText || st.text).slice(0, 500), st.text);
    }
    scanButtons();
  }

  // ---------- 偵測「我同意」按鈕（條款直接顯示在頁面上的對話框） ----------

  function isVisible(el) {
    return !!(el.offsetParent || el.getClientRects().length);
  }

  // 從按鈕往上找，第一個裝著夠長條款文字的區塊
  function termsBoxNear(btn) {
    let node = btn.parentElement;
    for (let i = 0; node && i < 6 && node !== document.body; i++, node = node.parentElement) {
      const text = blockText(node);
      if (text.length < INLINE_MIN) continue;
      if (text.length > 300000) return null;
      const label = btn.innerText || btn.value || "";
      return DOC_RE.test(label) || DOC_RE.test(text.slice(0, 400)) ? node : null;
    }
    return null;
  }

  function isAgreeButton(el) {
    if (el.dataset.consentTenSeconds) return false;
    const label = cjkLabel(el.innerText || el.value);
    if (!label || label.length > 40 || REFUSE_RE.test(label)) return false;
    // 按鈕要以「同意」開頭（「我已閱讀並同意」「同意並繼續」），或本身就很短（「閱讀完畢，同意」）；
    // 否則像「…屬於必要同意」這種說明文字的連結卡片也會被當成同意按鈕
    return AGREE_START_RE.test(label) || (label.length <= 12 && AGREE_RE.test(label));
  }

  function scanButtons() {
    const buttons = [...document.querySelectorAll(BUTTON_SELECTOR)].filter(isAgreeButton);
    for (const btn of buttons) {
      if (tracked.has(btn) || !isVisible(btn)) continue;
      if (!btn.matches(NATIVE_BUTTON)) {
        // 真正按鈕裡面的文字（<button><span class="btn-text">同意</span></button>）：交給外面的按鈕
        if (btn.parentElement && btn.parentElement.closest(NATIVE_BUTTON)) continue;
        // 包著真正按鈕的樣式容器（例如 class="btn-wrap"）：交給裡面的按鈕
        if (buttons.some((other) => other !== btn && btn.contains(other) && other.matches(NATIVE_BUTTON))) continue;
        // 兩層都是樣式按鈕（<span class="btn"><span class="btn-text">同意</span></span>）：交給外層，整顆都能點
        if (buttons.some((other) => other !== btn && other.contains(btn))) continue;
      }
      // 已經在追蹤的勾選框旁邊的連結、按鈕不算
      if ([...tracked.values()].some((s) => s.container.contains(btn))) continue;
      const box = termsBoxNear(btn);
      if (box) trackButton(btn, box, cjkLabel(btn.innerText || btn.value));
    }
  }

  function inlineTitle(box, label) {
    const h = box.querySelector("h1, h2, h3, h4, [role=heading]");
    const heading = h && h.textContent.replace(/\s+/g, " ").trim();
    if (heading && heading.length <= 40) return heading;
    return docNames(label)[0] || document.title || "頁面上的條款";
  }

  function makePill(state) {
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
    return pill;
  }

  function trackButton(btn, box, label) {
    const state = {
      kind: "button", cb: btn, container: box, consentText: label,
      inline: box, inlineTitle: inlineTitle(box, label),
      analysis: null, result: null, docTexts: {}, recorded: false, autoOpened: true,
    };
    tracked.set(btn, state);
    btn.insertAdjacentElement("afterend", makePill(state));
    // 條款對話框一出現就顯示卡片：按下「我同意」之後對話框通常馬上關閉，來不及看
    openPanel(state);
    // 按下「我同意」就是同意，直接記錄（在頁面跳轉前送出）
    btn.addEventListener("click", () => record(state, true), true);
  }

  function track(cb, container, consentText, statement = null) {
    const state = { kind: cb.type, cb, container, consentText, statement, analysis: null, result: null, docTexts: {}, recorded: false, autoOpened: false };
    tracked.set(cb, state);

    const pill = makePill(state);
    if (container.tagName === "LABEL") container.insertAdjacentElement("afterend", pill);
    else container.appendChild(pill);

    // 記下還沒勾選時，哪些送出按鈕是不能按的（勾選後變成可以按，代表這是必要同意）
    state.lockedButtons = cb.checked ? [] : lockedCommitButtons(cb);

    // 第一次勾選時自動顯示卡片（不擋住勾選本身）
    cb.addEventListener("change", () => {
      if (cb.checked && !state.autoOpened) {
        state.autoOpened = true;
        openPanel(state);
      }
    });
  }

  // ---------- 判斷是否必要同意：觀察網頁行為（只觀察，不替使用者勾選或點擊） ----------

  function isDisabledButton(btn) {
    if (btn.disabled || btn.getAttribute("aria-disabled") === "true") return true;
    if (/(^|[\s_-])(disabled?|inactive)([\s_-]|$)/i.test(btn.getAttribute("class") || "")) return true;
    return getComputedStyle(btn).pointerEvents === "none";
  }

  function commitButtons(cb) {
    const scope = cb.form || document;
    return [...scope.querySelectorAll('button, input[type="submit"], input[type="button"], a[role="button"], [role="button"], a[class*="btn"]')]
      .filter((b) => {
        if (b.dataset.consentTenSeconds) return false;
        const text = (b.innerText || b.value || "").trim();
        return text && text.length < 20 && COMMIT_RE.test(text) && isVisible(b);
      });
  }

  function lockedCommitButtons(cb) {
    return commitButtons(cb).filter(isDisabledButton);
  }

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  // 任何一個勾選改變後，重新記錄其他「還沒勾」的勾選框所面對的按鈕狀態。
  // 這樣按鈕變成可以按時，只會算在最後勾的那一個身上，不會誤判之後才勾的選擇性同意。
  let lockTimer = null;
  document.addEventListener("change", (e) => {
    if (!tracked.has(e.target)) return;
    clearTimeout(lockTimer);
    lockTimer = setTimeout(() => {
      for (const st of tracked.values()) {
        if (st.kind !== "button" && !st.cb.checked) st.lockedButtons = lockedCommitButtons(st.cb);
      }
    }, 300);
  }, true);

  async function domSignals(state) {
    if (state.kind === "button") return { gate_button: true };
    const cb = state.cb;
    const signals = {
      required: cb.required || cb.getAttribute("aria-required") === "true",
      unlocks_submit: false,
      has_decline_option: false,
    };
    if (cb.type === "radio" && cb.name) {
      const group = document.querySelectorAll(`input[type="radio"][name="${CSS.escape(cb.name)}"]`);
      signals.has_decline_option = [...group].some((r) => r !== cb && REFUSE_RE.test(radioLabelText(r)));
    }
    if (cb.checked && state.lockedButtons && state.lockedButtons.length) {
      await sleep(300); // 等網頁的程式更新按鈕狀態
      signals.unlocks_submit = state.lockedButtons.some((b) => b.isConnected && !isDisabledButton(b));
    }
    return signals;
  }

  // ---------- 讀取條款 ----------

  const pageUrl = () => location.href.split("#")[0];
  // 送到後端的網址不帶查詢參數：訂票流程的網址常常夾帶訂位資料或登入代碼（例如 ?data=…、?session=…）
  const stripQuery = (url) => {
    try {
      const u = new URL(url);
      return u.origin + u.pathname;
    } catch {
      return url;
    }
  };
  const squash = (s) => (s || "").normalize("NFKC").replace(/\s+/g, "");

  // 沒有真正網址的連結（href="#"、javascript:），要靠 onclick 或頁面上的彈出視窗找條款
  const isPseudoHref = (raw) => !raw || raw === "#" || /^javascript:/i.test(raw);

  const LINK_SELECTOR = "a[href], a[onclick], [data-href], [data-url]";
  const DOC_LINK_RE = new RegExp(DOC_RE.source + "|細則|規定|規範|條例", "i");

  function collectLinks(elements, out, seen) {
    for (const a of elements) {
      const raw = (a.getAttribute("href") || "").trim();
      if (/^(mailto:|tel:)/i.test(raw)) continue;
      if (!(a.textContent || "").trim()) continue;
      const key = isPseudoHref(raw) ? `text:${squash(a.textContent)}` : a.href;
      if (seen.has(key)) continue;
      seen.add(key);
      out.push(a);
      if (out.length >= MAX_DOCS) break;
    }
    return out;
  }

  // 勾選文字裡沒有連結時（例如條款連結列在勾選框上方的清單），往外找附近的條款連結：
  // 勾選文字要提到條款（「接受條款及細則」）才找；最多往上 4 層、不超出表單；
  // 只取文字像文件名稱的連結，離勾選框最近的那一層優先
  function nearbyTermLinks(state) {
    if (!DOC_LINK_RE.test(state.consentText || "")) return [];
    let node = state.container.parentElement;
    for (let i = 0; node && i < 4 && node !== document.body; i++, node = node.parentElement) {
      const links = [...node.querySelectorAll(LINK_SELECTOR)].filter((a) => {
        const label = cjkLabel(a.textContent);
        if (!label || label.length > 40 || !DOC_LINK_RE.test(label) || !isVisible(a)) return false;
        // 屬於別的勾選框的連結不要搶
        return ![...tracked.values()].some((s) => s !== state && s.container.contains(a));
      });
      if (links.length) return collectLinks(links, [], new Set());
      if (node.tagName === "FORM") break;
    }
    return [];
  }

  function linksOf(state) {
    if (state.kind === "button") return [];
    const own = collectLinks(state.container.querySelectorAll(LINK_SELECTOR), [], new Set());
    return own.length ? own : nearbyTermLinks(state);
  }

  function blockText(root) {
    let out = "";
    const walk = (node) => {
      if (node.nodeType === Node.TEXT_NODE) {
        out += node.nodeValue;
        return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) return;
      if (node !== root && node.matches(SKIP_SELECTOR)) return;
      if (node.dataset && node.dataset.consentTenSeconds) return;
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

  // 勾選文字裡提到的文件名稱
  function docNames(text) {
    const names = [];
    for (const m of (text || "").matchAll(DOC_NAME_RE)) {
      const name = m[1].replace(/^(?:我已閱讀並同意|我已閱讀|閱讀並同意|我同意|同意|並同意|及|與|和|暨|相關)+/, "");
      if (name.length >= 2 && !names.includes(name)) names.push(name);
    }
    return names.slice(0, MAX_DOCS);
  }

  // 從 onclick、data-href 等屬性找出條款網址，例如 onclick="window.open('/terms.html')"
  function urlFromAttributes(a) {
    const candidates = [a.dataset.href, a.dataset.url, a.dataset.link];
    const js = `${a.getAttribute("onclick") || ""} ${a.getAttribute("href") || ""}`;
    const m = js.match(/(?:window\.open|location\.assign|location\.replace)\s*\(\s*['"]([^'"]+)['"]|location(?:\.href)?\s*=\s*['"]([^'"]+)['"]/);
    if (m) candidates.push(m[1] || m[2]);
    for (const c of candidates) {
      if (!c) continue;
      try {
        const u = new URL(c, location.href);
        if (/^https?:$/.test(u.protocol)) return u.href;
      } catch { /* 不是網址 */ }
    }
    return null;
  }

  // 頁面上已經有的條款全文（彈出視窗常常預先放在頁面裡、只是隱藏起來）：
  // 找開頭附近出現文件名稱、而且夠長的最小區塊
  function findInlineDoc(name, exclude) {
    const key = squash(name);
    if (key.length < 2) return null;
    let best = null;
    let bestLen = Infinity;
    for (const el of document.body.querySelectorAll("div, section, article, dialog, aside, main, td, pre")) {
      if (exclude && el.contains(exclude)) continue;
      if (el.dataset.consentTenSeconds) continue;
      const len = (el.textContent || "").length;
      if (len < NAMED_MIN || len >= bestLen || len > 300000) continue;
      if (!squash(el.textContent.slice(0, 400)).includes(key)) continue;
      best = el;
      bestLen = len;
    }
    return best;
  }

  function inlineDocument(el, title) {
    // 同一頁可能有好幾份條款，用錨點區分，卡片上的結果才不會互相蓋掉
    const anchor = el.id || `terms-${encodeURIComponent(squash(title).slice(0, 30))}`;
    return { url: `${pageUrl()}#${anchor}`, title, text: blockText(el) };
  }

  async function loadDocument(a, state) {
    const raw = (a.getAttribute("href") || "").trim();
    const linkTitle = (a.textContent || "").replace(/\s+/g, " ").trim();
    // 同一頁的彈出視窗或錨點
    const targetId = a.getAttribute("aria-controls") || (a.dataset.bsTarget || a.dataset.target || "").replace(/^#/, "") ||
      (raw.startsWith("#") ? raw.slice(1) : "");
    if (targetId) {
      const el = document.getElementById(targetId);
      if (el) return inlineDocument(el, linkTitle);
    }
    const url = isPseudoHref(raw) ? urlFromAttributes(a) : a.href;
    // 使用者按「開啟原文」後，從那個分頁補讀到的內容
    const filled = url && state.filled && state.filled[url];
    // 這種條款是依使用者這次的操作產生的（例如依訂位顯示的票價規則），網址只送「網站＋路徑」，
    // 原本的完整網址只留在本機給「開啟原文」用
    if (filled && filled.text) return { url: stripQuery(url), openUrl: url, title: filled.title || linkTitle, text: filled.text };
    if (filled && filled.error) return { url, title: linkTitle, error: filled.error };
    let error = null;
    let fetched = null;
    if (url) {
      const res = await send("FETCH_DOC", { url });
      if (res.ok) {
        const { title, text } = extractFromHtml(res.html);
        fetched = { url, title: title || linkTitle, text };
        if (squash(text).length >= 200) return fetched;
      } else {
        error = res.error;
      }
    }
    // 讀不到網址、或讀到的內容很少（網頁要執行程式才顯示）時，找頁面上已經有的條款內容
    const el = findInlineDoc(linkTitle, state.container);
    if (el) return inlineDocument(el, linkTitle);
    if (fetched && squash(fetched.text).length >= 20) return fetched;
    if (fetched) error = "這份條款的網頁要執行程式才會顯示內容，沒辦法自動讀取，請點連結直接閱讀。";
    return {
      url: url || pageUrl(),
      title: linkTitle,
      error: error || "這份條款要點開才會載入，沒辦法自動讀取，請點連結直接閱讀。",
    };
  }

  // 每個勾選背後要讀的文件：連結優先；沒有連結時，用勾選文字裡的文件名稱找頁面上的條款
  async function loadDocuments(state) {
    if (state.kind === "button") return [inlineDocument(state.inline, state.inlineTitle)];
    const docs = [];
    for (const a of linksOf(state)) docs.push(await loadDocument(a, state)); // 一份一份讀，不同時發出大量請求
    if (!docs.length) {
      for (const name of docNames(state.consentText)) {
        const el = findInlineDoc(name, state.container);
        if (el) docs.push(inlineDocument(el, name));
      }
    }
    if (!docs.length && state.statement) {
      docs.push({ url: `${pageUrl()}#consent-statement-${squash(state.statement).length}`, title: "頁面上的同意聲明",
        text: state.statement });
    }
    return docs;
  }

  function analyze(state) {
    if (state.analysis) return state.analysis;
    state.analysis = (async () => {
      const signals = await domSignals(state);
      const docs = await loadDocuments(state);
      if (!docs.length) {
        return { requirement: "unknown", documents: [], error: "這個勾選沒有連結到條款文件，請直接閱讀頁面上的說明。" };
      }
      for (const d of docs) if (d.text) state.docTexts[d.url] = d.text;
      const ok = docs.filter((d) => !d.error);
      const result = await send("API", {
        path: "/api/analyze",
        method: "POST",
        body: {
          page_url: stripQuery(pageUrl()),
          consent_text: state.consentText.slice(0, 500),
          dom_required: state.kind === "button" ? null : state.cb.required || null,
          dom_signals: signals,
          documents: ok.map(({ url, title, text }) => ({ url, title, text: text.slice(0, 200000) })),
        },
      });
      // 讀取失敗的文件也列出來，提醒使用者自己看
      const byUrl = new Map(result.documents.map((d) => [d.url, d]));
      result.documents = docs.map((d) => {
        const r = byUrl.get(d.url);
        if (!r) return d;
        return d.openUrl ? { ...r, open_url: d.openUrl } : r;
      });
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
    panelState = null;
  }

  async function openPanel(state) {
    const root = ensurePanel();
    panelState = state;
    const handlers = {
      onOpenDoc: (url) => send("WATCH_DOC", { url }).catch(() => {}),
      onClose: closePanel,
      onConfirm: async (id) => send("API", { path: `/api/results/${id}/confirm`, method: "POST",
        body: { device_id: await send("GET_DEVICE_ID") } }),
      onReport: async (id, message) => send("API", { path: `/api/results/${id}/report`, method: "POST",
        body: { device_id: await send("GET_DEVICE_ID"), message } }),
      originalQuote: (url, quote) => originalQuote(state, url, quote),
    };
    const count = Math.max(1, linksOf(state).length || docNames(state.consentText).length);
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
      page_url: pageUrl(),
      page_title: document.title,
      consent_text: state.consentText.slice(0, 300),
      requirement: result ? result.requirement : "unknown",
      requirement_reason: result ? result.requirement_reason : "",
      requirement_inferred: result ? !!result.requirement_inferred : false,
      recorded_at: new Date().toISOString(),
      // 自動模式且確定送出 → 直接算確認；詢問模式或不確定 → 先標為未確認
      status: settings.recordMode === "auto" && certain ? "confirmed" : "unconfirmed",
      source: settings.recordMode,
      documents: result ? summarize(result)
        : state.kind === "button" ? [{ url: pageUrl(), title: state.inlineTitle }]
        : linksOf(state).map((a) => ({ url: urlFromAttributes(a) || a.href || pageUrl(), title: a.textContent.trim() })),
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
      if (state.kind !== "button" && state.cb.checked && !state.recorded && (scope === document || scope.contains(state.cb))) {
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

  // ---------- 開啟原文後補讀 ----------

  // 原分頁：收到新分頁讀到的內容，補進對應的勾選，重新分析；卡片開著就更新
  chrome.runtime.onMessage.addListener((msg) => {
    if (!msg || msg.type !== "DOC_FILLED") return false;
    for (const state of tracked.values()) {
      const docs = (state.result && state.result.documents) || [];
      if (!docs.some((d) => d.url === msg.docUrl && d.error)) continue;
      state.filled = { ...(state.filled || {}),
        [msg.docUrl]: msg.text ? { title: msg.title, text: msg.text } : { error: msg.error } };
      state.analysis = null;
      if (panelState === state) openPanel(state);
      else analyze(state);
    }
    return false;
  });

  // 送出前遮蔽明顯的個資格式。只用在「開啟原文後補讀」的頁面：這種頁面是依使用者這次的訂位或操作產生的，
  // 可能夾帶個人資料。姓名沒有固定格式，只能遮蔽寫在「姓名：」這類標籤後面的。
  const MASK = "〔已遮蔽〕";
  const MASK_RULES = [
    // 姓名、訂位代號等：遮蔽標籤後面的值
    [/((?:旅客|乘客|會員|持卡人)?姓名|passenger name|訂位代號|訂位編號|訂單編號|預訂編號|確認編號|會員編號|會員卡號|PNR|booking ref(?:erence)?(?: number)?|confirmation (?:number|code))(\s*[:：#]\s*)([^\n，,；;]{1,40})/gi, // 要有冒號：條款裡「姓名、電話等個人資料」這種說明不遮
      (_m, label, sep) => label + sep + MASK],
    [/[\w.+-]+@[\w-]+(?:\.[\w-]+)+/g, () => MASK], // email
    [/\b[A-Z][12489]\d{8}\b/g, () => MASK], // 身分證、居留證號
    [/(?:\+?886[-\s]?|\b0)9\d{2}[-\s]?\d{3}[-\s]?\d{3}\b/g, () => MASK], // 手機
    // 會員號等長串數字：連續 11 位以上
    [/\b\d{11,}\b/g, () => MASK],
    // 卡號：「4 位一組 × 4」而且通過信用卡檢查碼；金額表（1500 2000 3000 4000）不算
    [/\b\d{4}(?:[ -]\d{4}){3}\b/g, (m) => (luhnValid(m.replace(/\D/g, "")) ? MASK : m)],
  ];

  function luhnValid(digits) {
    let sum = 0;
    for (let i = 0; i < digits.length; i++) {
      let d = Number(digits[digits.length - 1 - i]);
      if (i % 2 === 1) {
        d *= 2;
        if (d > 9) d -= 9;
      }
      sum += d;
    }
    return sum % 10 === 0;
  }

  function maskPersonal(text) {
    let count = 0;
    let out = text;
    for (const [re, fn] of MASK_RULES) {
      out = out.replace(re, (...args) => {
        const r = fn(...args);
        if (r !== args[0]) count++;
        return r;
      });
    }
    return { text: out, count };
  }

  function pageDocText() {
    const root = document.querySelector("main, article, [role=main]") || document.body;
    return root ? blockText(root) : "";
  }

  // 條款分頁：如果這是使用者剛從卡片打開的條款，等網頁顯示內容後讀取已顯示的文字送回去
  async function readOpenedDoc() {
    let watch = null;
    try {
      watch = await send("DOC_TAB_CHECK");
    } catch {
      return;
    }
    if (!watch) return;
    let last = -1;
    for (let i = 0; i < 30; i++) { // 最多等 30 秒
      await new Promise((r) => setTimeout(r, 1000));
      const text = pageDocText();
      const len = squash(text).length;
      if (len >= 200 && len === last) { // 內容夠長、而且一秒內沒有再變，表示網頁顯示完了
        const masked = maskPersonal(text.slice(0, 200000));
        await send("DOC_TAB_TEXT", { id: watch.id, title: document.title, text: masked.text }).catch(() => {});
        showReadToast(masked.count);
        return;
      }
      last = len;
    }
    await send("DOC_TAB_TEXT", { id: watch.id,
      error: "開啟原文後仍讀不到條款內容，請直接閱讀原文。" }).catch(() => {});
  }

  function showReadToast(maskedCount) {
    const host = document.createElement("div");
    host.dataset.consentTenSeconds = "toast";
    host.style.cssText = "position:fixed;bottom:16px;right:16px;z-index:2147483646;background:#24292f;color:#fff;" +
      "font:13px/1.5 system-ui,sans-serif;padding:8px 12px;border-radius:8px;box-shadow:0 4px 12px rgba(0,0,0,.2);";
    host.textContent = "同意前十秒：已讀取這份條款，回到原本的分頁就能看到分析。" +
      (maskedCount ? `（已先遮蔽 ${maskedCount} 處可能的個人資料）` : "");
    document.documentElement.appendChild(host);
    setTimeout(() => host.remove(), 6000);
  }

  // ---------- 啟動 ----------

  readOpenedDoc();
  scan();
  let timer = null;
  new MutationObserver(() => {
    clearTimeout(timer);
    timer = setTimeout(scan, 500);
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
