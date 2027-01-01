#!/usr/bin/env python3
"""fridge-server API E2E (Phase 34 배포 전 리허설용).

운영 DB 복제본 위에 띄운 임시 서버를 대상으로 실행합니다. 운영 서버에 직접 실행하지 마세요
(테스트 계정·가구·품목이 생성됩니다). 절차: docs/04-guides/03-testing-strategy.md 4.5절.

Usage: python3 e2e_api.py http://127.0.0.1:18000/api/v1 <FAMILY_REGISTRATION_CODE>
표준 라이브러리만 사용합니다 (VM에 추가 설치 불필요).
"""
import datetime
import json
import struct
import sys
import time
import urllib.error
import urllib.request
from urllib.parse import urlsplit

BASE = sys.argv[1].rstrip("/")
REG = sys.argv[2]
results = []


def req(method, path, body=None, token=None, raw=None, ctype=None):
    url = path if path.startswith("http") else BASE + path
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(url, data=data, method=method)
    if data is not None:
        r.add_header("Content-Type", ctype or "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            b = resp.read()
            is_json = resp.headers.get_content_type() == "application/json"
            return resp.status, (json.loads(b) if b and is_json else b)
    except urllib.error.HTTPError as e:
        b = e.read()
        try:
            return e.code, json.loads(b)
        except Exception:
            return e.code, b


def check(name, cond, detail=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ("" if cond else f"  -> {str(detail)[:300]}"))
    return cond


def err_code(body):
    return body.get("error", {}).get("code") if isinstance(body, dict) else None


def rows(body):
    return body if isinstance(body, list) else body.get("items", []) if isinstance(body, dict) else []


sfx = str(int(time.time()))[-6:]
PW = "E2e-Passw0rd!" + sfx
UA, UB = "e2ea" + sfx, "e2eb" + sfx

# 1. health
s, b = req("GET", "/health")
check("health 200", s == 200 and isinstance(b, dict) and b.get("status") == "healthy", b)
check("health hides download url", isinstance(b, dict) and "android_download_url" not in b, b)

# 2. auth
s, b = req("POST", "/auth/register", {"username": UA, "password": PW, "nickname": "E2E-A", "registration_code": "wrong-code"})
check("register wrong code -> 403 INVALID_REGISTRATION_CODE", s == 403 and err_code(b) == "INVALID_REGISTRATION_CODE", (s, b))
s, a = req("POST", "/auth/register", {"username": UA, "password": PW, "nickname": "E2E-A", "registration_code": REG})
check("register A 201", s == 201 and "access_token" in a, (s, a))
s, b = req("POST", "/auth/register", {"username": UA, "password": PW, "nickname": "dup", "registration_code": REG})
check("register duplicate -> 409", s == 409 and err_code(b) == "USERNAME_ALREADY_EXISTS", (s, b))
s, bb = req("POST", "/auth/register", {"username": UB, "password": PW, "nickname": "E2E-B", "registration_code": REG})
check("register B 201", s == 201, (s, bb))
s, b = req("POST", "/auth/login", {"username": UA, "password": "nope-wrong"})
check("login wrong pw -> 401", s == 401 and err_code(b) == "INVALID_CREDENTIALS", (s, b))
s, la = req("POST", "/auth/login", {"username": UA, "password": PW})
check("login A 200", s == 200 and "refresh_token" in la, (s, la))
TB = bb["access_token"]
s, rf = req("POST", "/auth/refresh", {"refresh_token": la["refresh_token"]})
check("refresh rotation 200", s == 200 and rf.get("refresh_token") != la["refresh_token"], (s, rf))
s, b = req("POST", "/auth/refresh", {"refresh_token": la["refresh_token"]})
# Phase 76·127: 유예 시간(AUTH_REFRESH_REUSE_GRACE_SECONDS, 기본 120초) 안의 옛 토큰 재사용은 응답 유실로 보고
# 후속 토큰이 살아 있으면 새 쌍을 200으로 재발급한다(유예 밖 재사용·로그아웃 뒤 재사용은 401).
check(
    "reuse old refresh token within grace -> 200 reissue (Phase 76)",
    s == 200 and isinstance(b, dict) and b.get("refresh_token") not in (None, la["refresh_token"], rf.get("refresh_token")),
    (s, b),
)
s, lb = req("POST", "/auth/login", {"username": UA, "password": PW})
TA = lb["access_token"]
s, b = req("GET", "/users/me")
check("users/me without token -> 401", s == 401, (s, b))
s, b = req("PATCH", "/users/me", {"nickname": "E2E-A2"}, token=TA)
check("PATCH users/me nickname", s == 200 and b.get("nickname") == "E2E-A2", (s, b))

# 3. household + invite + join
s, h = req("POST", "/households", {"name": "E2E House " + sfx, "create_default_locations": True}, token=TA)
check("create household", s in (200, 201) and "id" in h, (s, h))
H = h["id"]
s, b = req("GET", f"/households/{H}/locations", token=TB)
check("non-member B cannot read household (403/404)", s in (403, 404), (s, b))
s, inv = req("POST", f"/households/{H}/invites", {"expires_in_hours": 1, "max_uses": 1}, token=TA)
check("create invite", s in (200, 201) and "code" in inv, (s, inv))
s, b = req("POST", "/households/join", {"code": "ZZZZZZZZ"}, token=TB)
check("join bad code rejected", s in (400, 404), (s, b))
s, b = req("POST", "/households/join", {"code": inv.get("code")}, token=TB)
check("B joins with invite", s in (200, 201), (s, b))
s, b = req("GET", f"/households/{H}/members", token=TB)
check("members == 2", s == 200 and len(b) == 2, (s, b))

# 4. locations tree
s, locs = req("GET", f"/households/{H}/locations", token=TA)
check("default locations exist", s == 200 and len(locs) >= 1, (s, locs))
s, top = req("POST", f"/households/{H}/locations", {"name": "E2E 김치냉장고", "storage_type": "FRIDGE"}, token=TA)
check("create top location", s in (200, 201), (s, top))
s, sub = req("POST", f"/households/{H}/locations", {"name": "위칸", "parent_id": top.get("id")}, token=TB)
check("create sub location (B)", s in (200, 201) and sub.get("parent_id") == top.get("id"), (s, sub))
s, b = req("PATCH", f"/households/{H}/locations/{sub['id']}", {"name": "위칸-수정"}, token=TA)
check("rename location", s == 200 and b.get("name") == "위칸-수정", (s, b))

# 5. categories
s, cats = req("GET", f"/households/{H}/categories", token=TA)
check("categories seeded (>=7)", s == 200 and len(cats) >= 7, (s, cats))
s, cc = req("POST", f"/households/{H}/categories", {"name": "E2E소스", "icon": "sauce", "color_hex": "#FF8800"}, token=TA)
check("create custom category 201", s == 201 and cc.get("code"), (s, cc))
cat_code = cats[0]["code"] if isinstance(cats, list) and cats else "ETC"

# 6. items
exp = (datetime.date.today() + datetime.timedelta(days=3)).isoformat()
s, it = req("POST", f"/households/{H}/items", {"location_id": sub["id"], "name": "E2E 우유", "category": cat_code, "quantity": 2, "unit": "개", "expiry_date": exp, "expiry_type": "USE_BY", "memo": "e2e"}, token=TA)
check("create item", s in (200, 201) and it.get("location_path"), (s, it))
I = it["id"]
s, b = req("POST", f"/households/{H}/items", {"location_id": sub["id"], "name": "", "category": cat_code, "unit": "개", "expiry_type": "USE_BY"}, token=TA)
check("invalid item -> 422/400", s in (400, 422), (s, b))
s, b = req("GET", f"/households/{H}/items?location_id={top['id']}&include_sublocations=true", token=TB)
check("list items incl. sublocations (B sees A's item)", s == 200 and any(x["id"] == I for x in rows(b)), (s, b))
s, b = req("GET", f"/households/{H}/items/expiring?within_days=7", token=TB)
check("expiring includes item", s == 200 and any(x["id"] == I for x in rows(b)), (s, b))
s, b = req("PATCH", f"/households/{H}/items/{I}", {"quantity": 3, "location_id": top["id"]}, token=TB)
check("update item qty+move", s == 200 and b.get("quantity") == 3 and b.get("location_id") == top["id"], (s, b))
s, b = req("POST", f"/households/{H}/items/{I}/consume", {"amount": 1, "note": "e2e"}, token=TA)
check("partial consume -> qty 2 ACTIVE", s == 200 and b.get("quantity") == 2 and b.get("status") == "ACTIVE", (s, b))
s, b = req("POST", f"/households/{H}/items/{I}/consume", {}, token=TA)
check("full consume -> CONSUMED", s == 200 and b.get("status") == "CONSUMED", (s, b))
s, it2 = req("POST", f"/households/{H}/items", {"location_id": top["id"], "name": "E2E 두부", "category": cat_code, "unit": "모", "expiry_type": "NONE"}, token=TB)
check("create item2 (default quantity)", s in (200, 201), (s, it2))
s, b = req("POST", f"/households/{H}/items/{it2['id']}/discard", {}, token=TA)
check("discard -> DISCARDED", s == 200 and b.get("status") == "DISCARDED", (s, b))

# 6a. item lots (Phase 36): 기한 다른 묶음 → 목록 lots → 개봉 분할 → 묶음 소비 → FIFO 소비 → 다묶음 기한 PATCH 409 → 묶음 폐기
d10 = (datetime.date.today() + datetime.timedelta(days=10)).isoformat()
d20 = (datetime.date.today() + datetime.timedelta(days=20)).isoformat()
d3 = (datetime.date.today() + datetime.timedelta(days=3)).isoformat()
s, lt = req("POST", f"/households/{H}/items", {"location_id": sub["id"], "name": "E2E 김", "category": cat_code, "unit": "봉", "expiry_type": "BEST_BEFORE", "lots": [{"quantity": 2, "expiry_date": d10}, {"quantity": 1, "expiry_date": d20, "memo": "e2e"}]}, token=TA)
check("create item with 2 lots (sum 3, earliest expiry)", s == 201 and lt.get("quantity") == 3 and lt.get("expiry_date") == d10 and lt.get("lot_count") == 2, (s, lt))
L = lt["id"]
lot_a, lot_b = lt["lots"][0]["id"], lt["lots"][1]["id"]
s, b = req("GET", f"/households/{H}/items?location_id={sub['id']}", token=TB)
row = next((x for x in rows(b) if x["id"] == L), {})
check("list items includes lots (FIFO)", s == 200 and [x["id"] for x in row.get("lots", [])] == [lot_a, lot_b], (s, row))
s, b = req("POST", f"/households/{H}/items/{L}/lots/{lot_a}/open", {"quantity": 1, "expiry_date": d3}, token=TA)
opened = (b.get("lots") or [{}])[0] if isinstance(b, dict) else {}
check("open lot splits (3 lots, opened first, expiry d3)", s == 200 and b.get("lot_count") == 3 and opened.get("opened_at") and b.get("expiry_date") == d3, (s, b))
s, b = req("POST", f"/households/{H}/items/{L}/lots/{opened.get('id')}/consume", {"remaining_quantity": 0.5}, token=TB)
check("consume opened lot to 0.5 (item 2.5)", s == 200 and b.get("quantity") == 2.5, (s, b))
s, b = req("POST", f"/households/{H}/items/{L}/consume", {"amount": 1}, token=TA)
check("item consume FIFO (opened lot gone, 1.5 left, 2 lots)", s == 200 and b.get("quantity") == 1.5 and b.get("lot_count") == 2 and b["lots"][0]["quantity"] == 0.5, (s, b))
s, b = req("PATCH", f"/households/{H}/items/{L}", {"expiry_date": d3, "name": "E2E 김 수정"}, token=TA)
check("multi-lot expiry PATCH -> 409 ITEM_HAS_MULTIPLE_LOTS", s == 409 and err_code(b) == "ITEM_HAS_MULTIPLE_LOTS", (s, b))
s, b = req("POST", f"/households/{H}/items/{L}/lots/{lot_a}/discard", {}, token=TA)
check("discard lot (1 lot left, ACTIVE)", s == 200 and b.get("lot_count") == 1 and b.get("status") == "ACTIVE" and b.get("quantity") == 1, (s, b))
s, b = req("POST", f"/households/{H}/items/{L}/lots/{lot_b}/discard", {}, token=TA)
check("discard last lot -> item DISCARDED", s == 200 and b.get("status") == "DISCARDED" and b.get("lot_count") == 0, (s, b))

# 6b. photo upload (minimal WebP container; server validates RIFF/WEBP signature)
webp = b"RIFF" + struct.pack("<I", 4 + 18) + b"WEBP" + b"VP8L" + struct.pack("<I", 10) + b"\x2f" + b"\x00" * 9
s, up = req("POST", f"/households/{H}/items/photo-upload-url", {"detail_size_bytes": len(webp), "thumb_size_bytes": len(webp), "content_type": "image/webp"}, token=TA)
if check("photo-upload-url issued", s in (200, 201) and up.get("detail_upload_url"), (s, up)):
    def local(u):
        # MEDIA_PUBLIC_BASE_URL 이 운영 도메인이어도 반드시 리허설 서버로 보낸다
        p = urlsplit(u).path
        return BASE + p.split("/api/v1", 1)[1] if "/api/v1" in p else BASE.rsplit("/api/v1", 1)[0] + p

    s1, _ = req("PUT", local(up["detail_upload_url"]), raw=webp, ctype="image/webp", token=TA)
    s2, _ = req("PUT", local(up["thumb_upload_url"]), raw=webp, ctype="image/webp", token=TA)
    check("PUT webp detail/thumb", s1 in (200, 201, 204) and s2 in (200, 201, 204), (s1, s2))
    s3, _ = req("PUT", local(up["detail_upload_url"]), raw=b"not-a-webp-file-xx", ctype="image/webp", token=TA)
    check("PUT non-webp rejected", s3 >= 400, s3)
    s, it3 = req("POST", f"/households/{H}/items", {"location_id": top["id"], "name": "E2E 사진품목", "category": cat_code, "unit": "개", "expiry_type": "NONE", "detail_image_key": up["detail_image_key"], "thumb_image_key": up["thumb_image_key"]}, token=TA)
    check("create item with photo", s in (200, 201) and it3.get("thumb_image_key"), (s, it3))
    s, b = req("GET", "/media/" + up["thumb_image_key"], token=TB)
    check("GET media as member", s == 200, s)
    s, b = req("GET", "/media/" + up["thumb_image_key"])
    check("GET media without auth -> 401", s == 401, s)
    s, b = req("PATCH", f"/households/{H}/items/{it3['id']}", {"clear_images": True}, token=TA)
    check("clear item images", s == 200 and not b.get("thumb_image_key"), (s, b))
    s, b = req("DELETE", f"/households/{H}/items/{it3['id']}", token=TA)
    check("delete item", s in (200, 204), (s, b))

# 7. activities
s, b = req("GET", f"/households/{H}/activities?limit=50", token=TB)
acts = rows(b)
check("activities recorded (>=5)", s == 200 and len(acts) >= 5, (s, b))
check("activity actor nicknames present", all(x.get("actor_nickname") for x in acts), acts[:2])

# 8. shopping
s, si = req("POST", f"/households/{H}/shopping-items", {"name": "E2E 계란", "category": cat_code, "quantity": 1, "unit": "판"}, token=TA)
check("add shopping item 201", s == 201, (s, si))
s, b = req("PATCH", f"/households/{H}/shopping-items/{si['id']}", {"is_purchased": True}, token=TB)
check("mark purchased by B", s == 200 and b.get("is_purchased") and b.get("purchased_by_nickname") == "E2E-B", (s, b))
s, si2 = req("POST", f"/households/{H}/shopping-items", {"name": "E2E 파", "category": cat_code, "quantity": 2, "unit": "단"}, token=TB)
s, b = req("POST", f"/households/{H}/shopping-items/clear-purchased", {}, token=TA)
check("clear purchased -> 1", s == 200 and b.get("deleted_count") == 1, (s, b))
s, b = req("DELETE", f"/households/{H}/shopping-items/{si2['id']}", token=TA)
check("delete shopping item 204", s == 204, (s, b))

# 8a. shopping -> inventory merge (Phase 38): 장보기 추가 → 구매 완료 → merge 입고 → 품목 lot_count 증가
def buy(name, qty, unit):
    s1, sh = req("POST", f"/households/{H}/shopping-items", {"name": name, "category": cat_code, "quantity": qty, "unit": unit}, token=TA)
    s2, _ = req("PATCH", f"/households/{H}/shopping-items/{sh.get('id')}", {"is_purchased": True}, token=TB)
    return sh.get("id") if s1 == 201 and s2 == 200 else None

MOVE = f"/households/{H}/shopping-items/move-to-inventory"
d5 = (datetime.date.today() + datetime.timedelta(days=5)).isoformat()
s, gm = req("POST", f"/households/{H}/items", {"location_id": sub["id"], "name": "E2E 조미김", "category": cat_code, "quantity": 1, "unit": "봉", "expiry_type": "BEST_BEFORE", "expiry_date": d10}, token=TA)
check("merge target item created", s == 201 and gm.get("lot_count") == 1, (s, gm))
G = gm["id"]
sh1 = buy("E2E 조미김", 2, "봉")
s, b = req("POST", MOVE, {"items": [{"shopping_item_id": sh1, "location_id": top["id"], "expiry_date": d5, "merge_into_item_id": G}]}, token=TB)
check("move merge -> merged_item_ids, no new item", s == 201 and b.get("merged_item_ids") == [G] and b.get("created_item_ids") == [] and b.get("moved_count") == 1, (s, b))
s, b = req("GET", f"/households/{H}/items/{G}", token=TA)
check("merged item lot_count 2, qty 3, earliest expiry, location kept", s == 200 and b.get("lot_count") == 2 and b.get("quantity") == 3 and b.get("expiry_date") == d5 and b.get("location_id") == sub["id"], (s, b))
sh_bad = buy("E2E 조미김", 1, "개")
s, b = req("POST", MOVE, {"items": [{"shopping_item_id": sh_bad, "location_id": sub["id"], "merge_into_item_id": G}]}, token=TA)
check("merge unit mismatch -> 409 MERGE_UNIT_MISMATCH", s == 409 and err_code(b) == "MERGE_UNIT_MISMATCH", (s, b))
s, b = req("GET", f"/households/{H}/shopping-items", token=TA)
check("unit mismatch rolled back (shopping item kept)", s == 200 and any(x.get("id") == sh_bad for x in rows(b)), (s, b))
req("DELETE", f"/households/{H}/shopping-items/{sh_bad}", token=TA)
# 다 먹은 품목(E2E 우유, CONSUMED) 재활성화 + 같은 요청에서 새 품목 섞기
sh_milk = buy("E2E 우유", 1, "개")
sh_new = buy("E2E 양파", 3, "개")
s, b = req("POST", MOVE, {"items": [{"shopping_item_id": sh_milk, "location_id": sub["id"], "expiry_date": d10, "merge_into_item_id": I}, {"shopping_item_id": sh_new, "location_id": sub["id"]}]}, token=TA)
check("mixed merge + new item", s == 201 and b.get("merged_item_ids") == [I] and len(b.get("created_item_ids") or []) == 1 and b.get("moved_count") == 2, (s, b))
s, b = req("GET", f"/households/{H}/items/{I}", token=TA)
check("consumed item reactivated by merge (ACTIVE, 1 lot)", s == 200 and b.get("status") == "ACTIVE" and b.get("lot_count") == 1 and b.get("quantity") == 1, (s, b))
# 기한 없는 품목(E2E 두부, NONE)에 기한 → 422
sh_tofu = buy("E2E 두부", 1, "모")
s, b = req("POST", MOVE, {"items": [{"shopping_item_id": sh_tofu, "location_id": sub["id"], "expiry_date": d10, "merge_into_item_id": it2["id"]}]}, token=TA)
check("merge expiry into NONE item -> 422", s == 422 and isinstance(b, dict) and "detail" in b, (s, b))
req("DELETE", f"/households/{H}/shopping-items/{sh_tofu}", token=TA)

# 9. category delete with move
s, b = req("DELETE", f"/households/{H}/categories/{cc['id']}?move_to_code=ETC", token=TA)
check("delete custom category", s in (200, 204), (s, b))

# 10. AI menu (stub mode -> no external cost)
s, b = req("PATCH", f"/households/{H}/location-settings", {"region_name": "서울 E2E구", "preferred_marts": "이마트"}, token=TA)
# Phase 265: 동네·단골 마트는 저장하지 않는다(Phase 263) — 예전 앱을 위해 200 은 돌려주되 값은 null 로 남는다
check("location-settings accepted, values stay null", s == 200 and b.get("region_name") is None and b.get("preferred_marts") is None, (s, b))
s, b = req("GET", "/households", token=TA)
mine = [x for x in rows(b) if x.get("id") == H]
check("household keeps no region/marts", s == 200 and len(mine) == 1 and mine[0].get("region_name") is None and mine[0].get("preferred_marts") is None, (s, b))
s, st = req("GET", f"/households/{H}/menu-recommendations/status", token=TA)
check("menu status (stub, no key leak)", s == 200 and st.get("ai_menu_mode") == "stub" and "openai_api_key" not in json.dumps(st), (s, st))
req("POST", f"/households/{H}/items", {"location_id": top["id"], "name": "E2E 계란", "category": cat_code, "quantity": 6, "unit": "개", "expiry_type": "NONE"}, token=TA)
s, mr = req("POST", f"/households/{H}/menu-recommendations", {}, token=TA)
check("menu recommendation (stub) created", s in (200, 201), (s, mr))
s, b = req("GET", f"/households/{H}/menu-recommendations", token=TB)
check("menu history visible to B", s == 200 and len(rows(b)) >= 1, (s, b))

# 11. membership: B leaves, then loses access
s, b = req("DELETE", f"/households/{H}/members/{bb['user']['id']}", token=TB)
check("B leaves household", s in (200, 204), (s, b))
s, b = req("GET", f"/households/{H}/items", token=TB)
check("B loses access after leaving", s in (403, 404), (s, b))

# 12. location delete cascade + logout
s, b = req("DELETE", f"/households/{H}/locations/{top['id']}?strategy=cascade", token=TA)
check("delete location cascade", s in (200, 204), (s, b))
s, b = req("POST", "/auth/logout", {"refresh_token": lb["refresh_token"]}, token=TA)
check("logout", s in (200, 204), (s, b))
s, b = req("POST", "/auth/refresh", {"refresh_token": lb["refresh_token"]})
check("refresh after logout rejected", s == 401, (s, b))

passed = sum(1 for _, ok in results if ok)
print(f"\nE2E RESULT: {passed}/{len(results)} passed")
sys.exit(0 if passed == len(results) else 1)
