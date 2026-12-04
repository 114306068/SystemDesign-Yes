from conftest import FakeAI, demo_doc, field, make_client

RAIL_CONSENT = "我已明確了解線上購票交易及取消/退票注意事項及個人資料保護政策，並且同意遵守所有規定。"


def analyze(client, docs, consent=RAIL_CONSENT, dom_required=True, page="https://demo.example/rail.html"):
    resp = client.post("/api/analyze", json={"page_url": page, "consent_text": consent,
                                               "dom_required": dom_required, "documents": docs})
    assert resp.status_code == 200, resp.text
    return resp.json()


def test_rail_card_two_documents(client):
    data = analyze(client, [demo_doc("rail-refund.html"), demo_doc("rail-privacy.html")])
    assert data["requirement"] == "required"
    refund, privacy = data["documents"]
    assert refund["doc_type"] == "transaction"
    assert field(refund, "cancel_fee")["value"] == "新臺幣20元"
    assert field(refund, "cancel_deadline")["value"] == "出發前30分鐘"
    assert privacy["doc_type"] == "privacy"
    assert field(privacy, "cross_border")["status"] == "no"
    # 每個有答案的欄位都附原文引文
    for doc in data["documents"]:
        for f in doc["fields"]:
            if f["status"] in ("yes", "no", "value"):
                assert f["quote"] and len(f["quote"]) <= 80


def test_full_text_is_not_stored(client):
    doc = demo_doc("rail-refund.html")
    analyze(client, [doc])
    from app.models import TermsVersion

    with client.app.state.session_factory() as db:
        version = db.query(TermsVersion).one()
        stored = " ".join(str(getattr(version, c.name)) for c in version.__table__.columns)
        assert "列車出發前30分鐘內或列車出發後" not in stored


def test_cache_hit_does_not_call_ai():
    ai = FakeAI([{"cancel_fee": {"status": "value", "value": "新臺幣20元", "quote": "每張車票酌收手續費新臺幣20元"}}])
    client = make_client(ai=ai, consensus_runs=2)
    first = analyze(client, [demo_doc("rail-refund.html")])
    assert ai.calls == 2  # 兩次分析取共識
    assert first["documents"][0]["cache_hit"] is False
    second = analyze(client, [demo_doc("rail-refund.html")])
    assert ai.calls == 2  # 快取命中，不再呼叫 AI
    assert second["documents"][0]["cache_hit"] is True
    assert field(second["documents"][0], "cancel_fee")["confidence"] == "ai"


def test_ai_missed_once_but_answer_is_grounded_and_matches_rules():
    # 第二次漏看，但第一次的答案引文對得上原文、也和規則抓到的 20 元一致：採用，不必標成無法判斷
    ai = FakeAI([
        {"cancel_fee": {"status": "value", "value": "新臺幣20元", "quote": "每張車票酌收手續費新臺幣20元"}},
        {"cancel_fee": {"status": "not_mentioned"}},
    ])
    client = make_client(ai=ai, consensus_runs=2)
    data = analyze(client, [demo_doc("rail-refund.html")])
    fee = field(data["documents"][0], "cancel_fee")
    assert fee["status"] == "value" and "20" in fee["value"]


def test_ai_conflicting_answers_still_undetermined():
    # 兩次給出不同的金額，規則也無法印證其中之一：仍然標成無法判斷
    ai = FakeAI([
        {"cancel_fee": {"status": "value", "value": "30分鐘", "quote": "列車出發前30分鐘"}},
        {"cancel_fee": {"status": "value", "value": "1日", "quote": "1日"}},
    ])
    client = make_client(ai=ai, consensus_runs=2)
    data = analyze(client, [demo_doc("rail-refund.html")])
    assert field(data["documents"][0], "cancel_fee")["status"] == "undetermined"


def test_consensus_runs_are_sent_concurrently():
    import time

    class SlowAI(FakeAI):
        def analyze(self, *args, **kwargs):
            time.sleep(0.4)
            return super().analyze(*args, **kwargs)

    ai = SlowAI([{"cancel_fee": {"status": "value", "value": "新臺幣20元", "quote": "每張車票酌收手續費新臺幣20元"}}])
    client = make_client(ai=ai, consensus_runs=3)
    start = time.perf_counter()
    analyze(client, [demo_doc("rail-refund.html")])
    assert ai.calls == 3
    assert time.perf_counter() - start < 1.0  # 排隊跑要 1.2 秒以上


def test_ai_hallucinated_quote_is_hidden():
    ai = FakeAI([{"cancel_fee": {"status": "value", "value": "新臺幣15元", "quote": "退票手續費每張新臺幣15元"}}])
    client = make_client(ai=ai, consensus_runs=1)
    data = analyze(client, [demo_doc("rail-refund.html")])
    f = field(data["documents"][0], "cancel_fee")
    assert f["status"] == "undetermined" and f["value"] is None


def test_joint_marketing_is_optional_and_lists_partners(client):
    consent = "我同意子公司間共同行銷及交互運用客戶資料同意條款（選擇性同意，不同意不影響信用卡申請）。"
    data = analyze(client, [demo_doc("bank-joint-marketing.html")], consent=consent, dom_required=False)
    assert data["requirement"] == "optional"
    jm = data["documents"][0]
    partners = field(jm, "partners")
    assert partners["count"] == 5
    assert "示範商業銀行股份有限公司" not in partners["value"]  # 提供資料的銀行本身不算分享對象
    assert partners["groups"][0]["name"].startswith("示範金融控股")
    assert field(jm, "can_refuse")["status"] == "yes"
    assert "0800" in field(jm, "withdraw_method")["value"]
    assert data["overview"]["partner_count"] == 5


def test_version_change_detection_and_diff(client):
    v1 = demo_doc("rail-refund.html")
    analyze(client, [v1])
    v1_hash = client.post("/api/analyze", json={"page_url": "https://demo.example/rail.html", "documents": [v1]}).json()["documents"][0]["content_hash"]

    v2 = {**demo_doc("rail-refund-v2.html"), "url": v1["url"]}  # 同一網址、內容改版
    data = analyze(client, [v2])
    diff = data["documents"][0]["changed_from_previous"]
    changed = {c["key"]: c for c in diff["changed_fields"]}
    assert changed["cancel_fee"]["before"] == "新臺幣20元" and changed["cancel_fee"]["after"] == "新臺幣30元"
    assert "cancel_deadline" in changed

    check = client.post("/api/versions/check", json={"items": [{"url": v1["url"], "content_hash": v1_hash}]}).json()
    item = check["items"][0]
    assert item["known"] and item["current"] is False
    assert any(c["key"] == "cancel_fee" for c in item["changes"]["changed_fields"])


def test_only_date_change_is_same_version(client):
    v1 = demo_doc("rail-refund.html")
    first = analyze(client, [v1])["documents"][0]
    changed_date = {**v1, "text": v1["text"].replace("2026年10月1日", "2026年11月30日")}
    second = analyze(client, [changed_date])["documents"][0]
    assert second["content_hash"] == first["content_hash"] and second["cache_hit"]


def test_votes_promote_to_community(client):
    data = analyze(client, [demo_doc("rail-refund.html")])
    rid = field(data["documents"][0], "cancel_fee")["result_id"]
    for i in range(3):
        r = client.post(f"/api/results/{rid}/confirm", json={"device_id": f"device-{i:04d}"}).json()
    assert r["confidence"] == "community"
    # 同一裝置重複投票不重複計算
    r = client.post(f"/api/results/{rid}/confirm", json={"device_id": "device-0000"}).json()
    assert r["confirm_votes"] == 3


def test_report_then_admin_correct_and_log(client, admin_headers):
    data = analyze(client, [demo_doc("rail-refund.html")])
    rid = field(data["documents"][0], "cancel_exceptions")["result_id"]
    client.post(f"/api/results/{rid}/report", json={"message": "應該寫清楚是颱風警報期間"})

    queue = client.get("/admin/api/queue", headers=admin_headers).json()["items"]
    assert any(i["result_id"] == rid and i["reports"] for i in queue)

    source_text = demo_doc("rail-refund.html")["text"]
    bad = client.post(f"/admin/api/results/{rid}/correct", headers=admin_headers,
                      json={"status": "value", "value": "颱風免收", "quote": "這句話原文沒有", "source_text": source_text})
    assert bad.status_code == 400  # 引文不在原文中，拒絕校正

    ok = client.post(f"/admin/api/results/{rid}/correct", headers=admin_headers, json={
        "status": "value", "value": "颱風、地震致停駛或颱風警報期間未搭乘，一年內退票免手續費",
        "quote": "因颱風、地震等天然災害致列車停駛", "reason": "使用者回報", "source_text": source_text})
    assert ok.status_code == 200 and ok.json()["confidence"] == "confirmed"

    logs = client.get(f"/admin/api/results/{rid}/logs", headers=admin_headers).json()["items"]
    assert logs and logs[0]["reason"] == "使用者回報"
    queue = client.get("/admin/api/queue", headers=admin_headers).json()["items"]
    assert all(i["result_id"] != rid for i in queue)


def test_confirmed_field_carries_over_to_new_version(client, admin_headers):
    v1 = demo_doc("rail-refund.html")
    data = analyze(client, [v1])
    rid = field(data["documents"][0], "cancel_exceptions")["result_id"]
    client.post(f"/admin/api/results/{rid}/approve", headers=admin_headers)

    v2 = {**demo_doc("rail-refund-v2.html"), "url": v1["url"]}
    new = analyze(client, [v2])["documents"][0]
    assert field(new, "cancel_exceptions")["confidence"] == "confirmed"  # 例外條款一字未改，沿用確認
    assert field(new, "cancel_fee")["confidence"] != "confirmed"


def test_admin_requires_token(client):
    assert client.get("/admin/api/stats").status_code == 401
    assert client.get("/admin/api/stats", headers={"X-Admin-Token": "wrong"}).status_code == 401


def test_blocked_website(client, admin_headers):
    client.put("/admin/api/websites/blocked.example", headers=admin_headers, json={"allowed": False})
    resp = client.post("/api/analyze", json={"page_url": "https://blocked.example/x", "documents": []})
    assert resp.status_code == 403


def test_disabled_field_not_produced(client, admin_headers):
    client.put("/admin/api/fields/cancel_exceptions", headers=admin_headers, json={"enabled": False})
    data = analyze(client, [demo_doc("rail-refund.html")])
    assert all(f["key"] != "cancel_exceptions" for f in data["documents"][0]["fields"])


def test_consent_sync_roundtrip(client):
    headers = {"X-Device-Id": "device-abcdef"}
    records = [{"id": "r1", "site": "demo.example", "status": "confirmed"}]
    assert client.put("/api/consents", headers=headers, json={"records": records}).json()["count"] == 1
    assert client.get("/api/consents", headers=headers).json()["records"] == records
    assert client.get("/api/consents", headers={"X-Device-Id": "other-device"}).json()["records"] == []
    client.delete("/api/consents", headers=headers)
    assert client.get("/api/consents", headers=headers).json()["records"] == []


def test_try_endpoint(client):
    doc = demo_doc("shop-membership.html")
    data = client.post("/api/try", json={"title": doc["title"], "text": doc["text"]}).json()
    assert field(data["documents"][0], "auto_renew")["status"] == "yes"


def test_pages_and_demo_version_toggle(client):
    for path in ["/", "/try", "/admin", "/demo/", "/demo/rail.html", "/static/card.js", "/robots.txt"]:
        assert client.get(path).status_code == 200, path
    assert "30分鐘" in client.get("/demo/terms/rail-refund.html").text
    client.post("/demo/api/rail-version")
    assert "1小時" in client.get("/demo/terms/rail-refund.html").text


class BrokenAI:
    """模擬 AI 服務出錯（例如金鑰無效、額度不足）。"""

    name = "llm:broken"

    def analyze(self, text, doc_type, fields, doc_type_name=""):
        raise RuntimeError("模擬的 AI 錯誤")


def test_ai_failure_shows_error_instead_of_500():
    client = make_client(ai=BrokenAI(), consensus_runs=1)
    data = analyze(client, [demo_doc("rail-refund.html")])
    doc = data["documents"][0]
    assert "AI 分析失敗" in doc["error"]
    # 失敗的結果不能被快取，修好之後要能重新分析
    from app.models import TermsVersion

    with client.app.state.session_factory() as db:
        assert db.query(TermsVersion).count() == 0
