/*
 * 十秒卡片的繪製程式（擴充功能與網頁版 /try 共用）。
 *
 * 設計原則（企劃書第九節）：
 * - 只描述條款寫了什麼，不給「建議你不要勾」之類的建議
 * - 每個判斷都能展開原文，並連回原網頁的那一段
 * - 清楚標示確定程度：人工已確認／使用者已確認／AI 初判／規則判斷／無法判斷
 * - 用中性的字眼，不用「危險」等情緒字眼
 */
(function (global) {
  const CARD_CSS = `
  :host { all: initial; }
  * { box-sizing: border-box; }
  .card { font-family: -apple-system, "PingFang TC", "Noto Sans TC", "Microsoft JhengHei", sans-serif;
    font-size: 14px; line-height: 1.5; color: #1f2328; background: #fff; border: 1px solid #d0d7de;
    border-radius: 12px; box-shadow: 0 8px 28px rgba(31,35,40,.18); width: 380px; max-height: 80vh;
    display: flex; flex-direction: column; overflow: hidden; }
  .head { display: flex; align-items: center; gap: 8px; padding: 12px 14px; border-bottom: 1px solid #eaeef2; }
  .brand { font-weight: 700; font-size: 15px; flex: 1; }
  .brand small { font-weight: 400; color: #656d76; margin-left: 6px; font-size: 12px; }
  .x { border: 0; background: none; font-size: 18px; cursor: pointer; color: #656d76; padding: 0 4px; }
  .body { overflow-y: auto; padding: 12px 14px; }
  .req { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-bottom: 10px; }
  .badge { display: inline-block; border-radius: 999px; padding: 2px 10px; font-size: 12px; font-weight: 600; }
  .b-required { background: #fff1e5; color: #9a3412; border: 1px solid #fdba74; }
  .b-optional { background: #e6f4ea; color: #166534; border: 1px solid #86efac; }
  .b-unknown { background: #f6f8fa; color: #57606a; border: 1px solid #d0d7de; }
  .reason { color: #656d76; font-size: 12px; width: 100%; }
  .overview { background: #f6f8fa; border-radius: 8px; padding: 8px 10px; font-size: 13px; margin-bottom: 10px; }
  .doc { border-top: 1px solid #eaeef2; padding-top: 10px; margin-top: 10px; }
  .doc:first-of-type { border-top: 0; margin-top: 0; padding-top: 0; }
  .doc-title { font-weight: 600; font-size: 14px; }
  .doc-meta { color: #656d76; font-size: 12px; margin: 2px 0 6px; }
  .type { background: #ddf4ff; color: #0550ae; border-radius: 4px; padding: 0 6px; font-size: 12px; margin-right: 6px; }
  .changed { background: #fff8c5; border: 1px solid #eac54f; border-radius: 6px; padding: 6px 8px; font-size: 12px; margin-bottom: 6px; }
  .err { color: #57606a; background: #f6f8fa; border-radius: 6px; padding: 6px 8px; font-size: 13px; }
  .row { padding: 6px 0; border-bottom: 1px dashed #eaeef2; }
  .row:last-child { border-bottom: 0; }
  .row-main { display: flex; gap: 8px; align-items: baseline; cursor: pointer; }
  .label { color: #57606a; width: 92px; flex: none; font-size: 13px; }
  .answer { flex: 1; font-weight: 600; word-break: break-word; }
  .answer.muted { color: #8c959f; font-weight: 400; }
  .conf { flex: none; font-size: 11px; border-radius: 4px; padding: 0 5px; white-space: nowrap; }
  .c-confirmed { background: #dafbe1; color: #116329; }
  .c-community { background: #ddf4ff; color: #0550ae; }
  .c-ai, .c-rules { background: #f6f8fa; color: #57606a; }
  .c-undetermined { background: #fff8c5; color: #7d4e00; }
  .detail { display: none; margin: 6px 0 2px 100px; font-size: 12px; }
  .row.open .detail { display: block; }
  .quote { background: #f6f8fa; border-left: 3px solid #8c959f; padding: 4px 8px; color: #1f2328; margin-bottom: 6px; }
  .hint { color: #57606a; font-size: 12px; margin-top: 4px; }
  .actions { display: flex; flex-wrap: wrap; gap: 6px; }
  .actions a, .actions button { font-size: 12px; border: 1px solid #d0d7de; background: #fff; border-radius: 6px;
    padding: 2px 8px; color: #0969da; cursor: pointer; text-decoration: none; font-family: inherit; }
  .actions button:disabled { color: #8c959f; cursor: default; }
  .foot { padding: 8px 14px; border-top: 1px solid #eaeef2; color: #656d76; font-size: 11px; }
  .loading { padding: 18px 0 14px; text-align: center; color: #656d76; }
  /* 讀取中的小動畫：一張條款，每一行依序被「讀過」，掃描線由上往下移動 */
  .ld-doc { position: relative; width: 58px; height: 72px; margin: 0 auto 12px; background: #fff;
    border: 2px solid #d0d7de; border-radius: 6px; padding: 12px 9px; overflow: hidden;
    animation: ld-float 2.4s ease-in-out infinite; }
  .ld-doc::before { content: ""; position: absolute; top: -2px; right: -2px; width: 14px; height: 14px;
    background: linear-gradient(225deg, #fff 50%, #d0d7de 50%); }
  .ld-line { display: block; height: 5px; border-radius: 3px; background: #eaeef2; margin-bottom: 7px;
    animation: ld-read 2.4s ease-in-out infinite; }
  .ld-line:nth-child(1) { width: 100%; animation-delay: 0s; }
  .ld-line:nth-child(2) { width: 82%; animation-delay: .3s; }
  .ld-line:nth-child(3) { width: 94%; animation-delay: .6s; }
  .ld-line:nth-child(4) { width: 60%; animation-delay: .9s; }
  .ld-scan { position: absolute; left: 0; right: 0; top: 0; height: 14px;
    background: linear-gradient(180deg, rgba(9,105,218,0), rgba(9,105,218,.22), rgba(9,105,218,0));
    animation: ld-scan 2.4s ease-in-out infinite; }
  .ld-text { font-size: 14px; color: #1f2328; font-weight: 600; }
  .ld-dots i { font-style: normal; animation: ld-dot 1.2s infinite; opacity: 0; }
  .ld-dots i:nth-child(2) { animation-delay: .2s; }
  .ld-dots i:nth-child(3) { animation-delay: .4s; }
  .ld-sub { font-size: 12px; margin-top: 6px; min-height: 18px; }
  @keyframes ld-read { 0%, 100% { background: #eaeef2; } 20%, 45% { background: #0969da; } }
  @keyframes ld-scan { 0% { top: -14px; } 100% { top: 72px; } }
  @keyframes ld-float { 0%, 100% { transform: translateY(0); } 50% { transform: translateY(-3px); } }
  @keyframes ld-dot { 0%, 20% { opacity: 0; } 40%, 100% { opacity: 1; } }
  @media (prefers-reduced-motion: reduce) {
    .ld-doc, .ld-line, .ld-scan, .ld-dots i { animation: none; opacity: 1; }
    .ld-scan { display: none; }
  }
  `;

  const STATUS_TEXT = { yes: "是", no: "否", not_mentioned: "條款未提及", undetermined: "無法判斷，請看原文" };
  const REQ = {
    required: ["b-required", "必要同意：不勾無法繼續"],
    optional: ["b-optional", "選擇性同意：可以不勾"],
    unknown: ["b-unknown", "未說明是否可以不勾"],
  };

  function el(tag, attrs, children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (k === "class") node.className = v;
      else if (k === "text") node.textContent = v;
      else if (k.startsWith("on")) node.addEventListener(k.slice(2), v);
      else if (v !== undefined && v !== null) node.setAttribute(k, v);
    }
    for (const c of [].concat(children || [])) {
      if (c === null || c === undefined) continue;
      node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
    }
    return node;
  }

  // 後端為了比對會把全形標點轉成半形；顯示時在中文之間換回全形，比較好讀
  const FULL = { ",": "，", ";": "；", ":": "：", "(": "（", ")": "）", "?": "？", "!": "！" };
  function prettify(s) {
    if (!s) return s;
    return s.replace(/([\u3400-\u9fff\uff00-\uffef])\s*([,;:?!])\s*(?=[\u3400-\u9fff0-9])/g, (_, a, p) => a + FULL[p])
      .replace(/([\u3400-\u9fff])\(/g, (_, a) => a + "（")
      .replace(/\)(?=[\u3400-\u9fff])/g, "）");
  }

  function answerText(f) {
    if (f.status === "value") return prettify(f.value || "");
    return STATUS_TEXT[f.status] || f.status;
  }

  // 文字片段連結的特殊字元要另外編碼
  function fragEnc(s) {
    return encodeURIComponent(s).replace(/-/g, "%2D").replace(/,/g, "%2C").replace(/&/g, "%26");
  }

  function textFragmentUrl(url, quote) {
    if (!url || !/^https?:/.test(url) || !quote) return url;
    const q = quote.trim();
    const base = url.split("#")[0];
    if (q.length <= 24) return `${base}#:~:text=${fragEnc(q)}`;
    return `${base}#:~:text=${fragEnc(q.slice(0, 12))},${fragEnc(q.slice(-12))}`;
  }

  function renderField(f, doc, handlers) {
    const muted = f.status === "not_mentioned" || f.status === "undetermined";
    const displayQuote = handlers.originalQuote ? handlers.originalQuote(doc.url, f.quote) : prettify(f.quote);
    const row = el("div", { class: "row" });
    const main = el("div", { class: "row-main", role: "button", tabindex: "0",
      onclick: () => row.classList.toggle("open"),
      onkeydown: (e) => { if (e.key === "Enter") row.classList.toggle("open"); } }, [
      el("span", { class: "label", text: f.label }),
      el("span", { class: "answer" + (muted ? " muted" : ""), text: answerText(f) }),
      el("span", { class: `conf c-${f.confidence}`, text: f.confidence_label }),
    ]);
    const detail = el("div", { class: "detail" });
    if (displayQuote) detail.appendChild(el("div", { class: "quote", text: `「${displayQuote}」` }));
    else if (f.status === "not_mentioned") detail.appendChild(el("div", { text: "條款中找不到相關內容。" }));
    else if (f.status === "undetermined") detail.appendChild(el("div", { text: "系統無法確定，為避免誤導而不顯示答案，請直接閱讀原文。" }));

    const actions = el("div", { class: "actions" });
    const openUrl = doc.open_url || doc.url; // 補讀的條款：送到後端的網址不帶查詢參數，開啟時用完整網址
    if (openUrl && /^https?:/.test(openUrl)) {
      actions.appendChild(el("a", { href: textFragmentUrl(openUrl, displayQuote), target: "_blank", rel: "noopener",
        text: displayQuote ? "在原文中查看" : "開啟原文" }));
    }
    if (handlers.onConfirm && displayQuote && f.confidence !== "confirmed") {
      const btn = el("button", { text: "原文確實這樣寫", onclick: async (e) => {
        e.stopPropagation(); btn.disabled = true;
        try { await handlers.onConfirm(f.result_id); btn.textContent = "已記下，謝謝"; }
        catch { btn.textContent = "送出失敗"; }
      } });
      actions.appendChild(btn);
    }
    if (handlers.onReport) {
      const btn = el("button", { text: "回報錯誤", onclick: async (e) => {
        e.stopPropagation();
        const msg = prompt(`「${f.label}」哪裡不對？（例如：原文寫的是 30 元）`);
        if (msg === null) return;
        btn.disabled = true;
        try { await handlers.onReport(f.result_id, msg); btn.textContent = "已回報"; }
        catch { btn.textContent = "送出失敗"; btn.disabled = false; }
      } });
      actions.appendChild(btn);
    }
    detail.appendChild(actions);
    row.append(main, detail);
    return row;
  }

  function renderDoc(doc, handlers) {
    const box = el("div", { class: "doc" });
    box.appendChild(el("div", { class: "doc-title", text: doc.title || doc.url }));
    if (doc.error) {
      box.appendChild(el("div", { class: "err", text: doc.error }));
      if (doc.url && /^https?:/.test(doc.url)) {
        // 開啟原文後，擴充功能會讀取那個分頁已顯示的內容，自動補上這份的分析
        const hint = handlers.onOpenDoc
          ? el("div", { class: "hint", text: "按「開啟原文」後，擴充功能會讀取那個分頁畫面上的條款文字，" +
            "先遮蔽明顯的個人資料（email、電話、證號、訂位代號等），再送去分析並補在這裡。" })
          : null;
        const open = () => {
          if (!handlers.onOpenDoc) return;
          handlers.onOpenDoc(doc.url);
          hint.textContent = "已開啟原文：等網頁顯示內容（幾秒鐘），讀取並遮蔽個人資料後，這裡會自動補上分析。";
        };
        box.appendChild(el("div", { class: "actions" }, [
          el("a", { href: doc.url, target: "_blank", rel: "noopener", text: "開啟原文", onclick: open }),
        ]));
        if (hint) box.appendChild(hint);
      }
      return box;
    }
    box.appendChild(el("div", { class: "doc-meta" }, [
      el("span", { class: "type", text: doc.doc_type_name }),
      `依據 ${doc.analyzed_at} 分析的版本`,
      doc.truncated ? "（條款過長，後段未分析）" : "",
    ]));
    if (doc.changed_from_previous && doc.changed_from_previous.changed_fields.length) {
      const names = doc.changed_from_previous.changed_fields
        .map((c) => `${c.label}（${c.before || "—"} → ${c.after || "—"}）`).join("、");
      box.appendChild(el("div", { class: "changed", text: `這份條款已更新，與 ${doc.changed_from_previous.previous_analyzed_at} 的版本相比有變動：${names}` }));
    }
    for (const f of doc.fields) box.appendChild(renderField(f, doc, handlers));
    return box;
  }

  // 讀取中：小動畫＋已等待秒數。依實測，第一次分析一份條款約 5–10 秒；伺服器休眠後喚醒最久約 2 分鐘
  function renderLoading(message) {
    const sub = el("div", { class: "ld-sub" });
    const box = el("div", { class: "loading", role: "status", "aria-live": "polite" }, [
      el("div", { class: "ld-doc", "aria-hidden": "true" }, [
        el("span", { class: "ld-line" }), el("span", { class: "ld-line" }),
        el("span", { class: "ld-line" }), el("span", { class: "ld-line" }),
        el("span", { class: "ld-scan" }),
      ]),
      el("div", { class: "ld-text" }, [
        String(message).replace(/[.…。]+$/, ""),
        el("span", { class: "ld-dots", "aria-hidden": "true" }, [el("i", { text: "." }), el("i", { text: "." }), el("i", { text: "." })]),
      ]),
      sub,
    ]);
    const started = Date.now();
    const timer = setInterval(() => {
      if (!box.isConnected) return clearInterval(timer); // 卡片已換成結果或關閉
      const sec = Math.floor((Date.now() - started) / 1000);
      if (sec >= 20) sub.textContent = `已等待 ${sec} 秒｜伺服器可能剛從休眠中喚醒，最久約需 2 分鐘`;
      else if (sec >= 3) sub.textContent = `已等待 ${sec} 秒｜第一次分析一份條款約需 5–10 秒`;
    }, 1000);
    return box;
  }

  function renderCard(root, data, handlers = {}) {
    root.innerHTML = "";
    root.appendChild(el("style", { text: CARD_CSS }));
    const card = el("div", { class: "card", role: "dialog", "aria-label": "同意前十秒" });
    const head = el("div", { class: "head" }, [
      el("div", { class: "brand" }, ["同意前十秒", el("small", { text: "你正要同意的內容" })]),
      handlers.onClose ? el("button", { class: "x", "aria-label": "關閉", text: "×", onclick: handlers.onClose }) : null,
    ]);
    const body = el("div", { class: "body" });

    if (data.loading) {
      body.appendChild(renderLoading(data.loading));
    } else if (data.error) {
      body.appendChild(el("div", { class: "err", text: data.error }));
    } else {
      const [cls, label] = REQ[data.requirement] || REQ.unknown;
      // 從條款類型推測出來的結果，說法要保守一點
      const text = data.requirement_inferred && data.requirement !== "unknown"
        ? `推測為${data.requirement === "required" ? "必要同意" : "選擇性同意"}`
        : label;
      const docs = data.documents || [];
      body.appendChild(el("div", { class: "req" }, [
        el("span", { class: `badge ${cls}`, text }),
        el("span", { class: "badge b-unknown", text: `這個勾選包含 ${docs.length} 份文件` }),
        data.requirement_reason ? el("span", { class: "reason", text: data.requirement_reason }) : null,
      ]));
      const ov = data.overview || {};
      if (ov.partner_count) {
        const groupText = ov.groups && ov.groups.length ? `（${ov.groups.join("、")}）` : "";
        body.appendChild(el("div", { class: "overview", text: `勾選後，資料可能分享給 ${ov.partner_count} 家公司${groupText}。` }));
      }
      for (const d of docs) body.appendChild(renderDoc(d, handlers));
    }
    card.append(head, body, el("div", { class: "foot", text: data.disclaimer || "本卡片只摘錄條款內容，不構成法律意見，一切以條款原文為準。點任一列可展開原文。" }));
    root.appendChild(card);
  }

  global.ConsentCard = { renderCard, answerText, prettify, textFragmentUrl, CARD_CSS };
})(typeof window !== "undefined" ? window : globalThis);
