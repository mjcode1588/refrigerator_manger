"""Phase 243: 서버와 워커가 거울처럼 가진 순수 함수의 입력→기대값 고정.

표는 `server/tests/fixtures/phase243_cases.json` 하나를 Rust 테스트
(`server/tests/phase243_golden.rs`)와 같이 읽는다. 한쪽만 고치면 그쪽 테스트가 깨진다.
"""

from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

import pytest

from app.services import ingredient_match as im
from app.services import menu_graph as mg
from app.services.rust_text import is_rust_alphanumeric, rust_trim

_FIXTURE = Path(__file__).resolve().parents[3] / "server" / "tests" / "fixtures"
CASES: dict[str, Any] = json.loads((_FIXTURE / "phase243_cases.json").read_text(encoding="utf-8"))


def _rows(key: str, at_least: int) -> list[dict[str, Any]]:
    rows = CASES[key]
    assert len(rows) >= at_least, f"{key}: {len(rows)}"
    return rows


def test_parse_amount_matches_the_shared_fixture() -> None:
    for row in _rows("parse_amount", 80):
        got = im.parse_amount(row["text"])
        want = row["expected"]
        if want is None:
            assert got is None, repr(row["text"])
            continue
        assert got is not None, repr(row["text"])
        assert math.isclose(got[0], want["value"], rel_tol=1e-9), repr(row["text"])
        assert got[1] == want["unit"], repr(row["text"])
    assert im.parse_amount(None) is None


def test_amount_insufficient_matches_the_shared_fixture() -> None:
    for row in _rows("amount_insufficient", 40):
        got = im.amount_insufficient(row["required"], row["quantity"], row["unit"])
        assert got is row["expected"], row


def test_cook_time_exceeds_matches_the_shared_fixture() -> None:
    for row in _rows("cook_time_exceeds", 40):
        assert mg.cook_time_exceeds(row["cook"], row["max"]) is row["expected"], row


def test_normalize_title_matches_the_shared_fixture() -> None:
    for row in _rows("normalize_title", 60):
        assert mg.normalize_title(row["title"]) == row["expected"], repr(row["title"])


def test_titles_overlap_matches_the_shared_fixture() -> None:
    for row in _rows("titles_overlap", 30):
        a, b = mg.normalize_title(row["a"]), mg.normalize_title(row["b"])
        assert mg.titles_overlap(a, b) is row["expected"], row
        assert mg.titles_overlap(b, a) is row["expected"], row


def test_urgency_score_matches_the_shared_fixture() -> None:
    for row in _rows("urgency_score", 70):
        got = mg.urgency_score(row["days"], row["opened"], row["storage_type"])
        assert got == row["expected"], row


def test_sort_by_urgency_matches_the_shared_fixture() -> None:
    for case in _rows("sort_by_urgency", 12):
        got = [
            [r["id"], r["days_until_expiry"], r["opened"], r["storage_type"]]
            for r in mg.sort_by_urgency(case["rows"])
        ]
        assert got == case["expected_order"], case["rows"]


@pytest.mark.parametrize(
    ("char", "expected"),
    [
        ("가", True),
        ("ㄱ", True),
        ("a", True),
        ("７", True),
        ("²", True),
        ("\u093e", True),  # 데바나가리 모음 기호(Mc) — isalnum() 은 False
        ("\u0e31", True),  # 태국어 모음 기호(Mn)
        ("Ⓐ", True),  # 동그라미 글자(So)
        ("\u0301", False),  # 결합 악센트는 Rust 도 글자가 아니다
        ("\u200b", False),
        ("🍳", False),
        ("-", False),
        (" ", False),
    ],
)
def test_is_rust_alphanumeric(char: str, expected: bool) -> None:
    assert is_rust_alphanumeric(char) is expected


def test_rust_trim_keeps_the_separators_python_alone_calls_space() -> None:
    assert rust_trim(" \t\u3000g\u00a0\n") == "g"
    assert rust_trim("\x1fg\x1c") == "\x1fg\x1c"
    assert rust_trim(" \x1f g") == "\x1f g"
    assert rust_trim("   ") == ""
    assert rust_trim("") == ""


def test_title_key_uses_the_same_character_rule() -> None:
    # 요리 종류 분류 키(`ingredient_match._title_key`)도 제목 비교 키와 같은 글자 판정을 쓴다.
    for row in _rows("normalize_title", 60):
        assert im._title_key(row["title"]) == row["expected"], repr(row["title"])
