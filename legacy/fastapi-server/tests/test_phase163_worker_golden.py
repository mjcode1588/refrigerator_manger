"""Phase 163: ingredient matching · dish type · pantry staple golden sets.

The JSON files in `tests/data/` are byte-identical to `server/tests/data/` (the Rust test
`phase163_golden.rs` compares them and checks the same expectations), so both passing means Rust
and Python agree on every pair (`skip` pairs: compared through their `current` value).
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

from app.services import ingredient_match as im

DATA = Path(__file__).with_name("data")
SERVER_DATA = Path(__file__).resolve().parents[3] / "server" / "tests" / "data"


def _load(name: str) -> dict[str, Any]:
    return json.loads((DATA / name).read_text(encoding="utf-8"))


INGREDIENT = _load("ingredient_match_golden.json")
DISH = _load("dish_type_golden.json")
PAIRS = INGREDIENT["pairs"]


@pytest.mark.parametrize("name", ["ingredient_match_golden.json", "dish_type_golden.json"])
def test_golden_files_match_server_copy(name: str) -> None:
    server = SERVER_DATA / name
    if not server.exists():  # worker packaged without the server tree
        pytest.skip("server tree not available")
    assert (DATA / name).read_bytes() == server.read_bytes()


def test_ingredient_match_golden_accuracy() -> None:
    assert len(PAIRS) >= 200
    assert len({(p["required"], p["inventory"]) for p in PAIRS}) == len(PAIRS)
    skipped = [p for p in PAIRS if p.get("skip")]
    assert len(skipped) * 20 <= len(PAIRS)
    false_pos: list[str] = []
    false_neg: list[str] = []
    for p in PAIRS:
        got = im.match_score(p["required"], p["inventory"]) is not None
        if p.get("skip"):
            assert p["skip_reason"]
            assert got == p["current"], p
            continue
        if got and not p["expect"]:
            false_pos.append(f"{p['required']} ↔ {p['inventory']}")
        elif not got and p["expect"]:
            false_neg.append(f"{p['required']} ↔ {p['inventory']}")
    total = len(PAIRS) - len(skipped)
    correct = total - len(false_pos) - len(false_neg)
    print(f"ingredient golden: {correct}/{total} (skip {len(skipped)})")
    assert false_pos == [] and false_neg == []


@pytest.mark.parametrize(
    ("required", "inventory"),
    [
        ("두부", "풀무원 국산콩 부침두부 300g"),
        ("밥", "CJ 햇반 210g"),
        ("햄", "스팸 클래식 200g"),
        ("참치", "동원참치 라이트스탠다드"),
        ("고추장", "해찬들 태양초 고추장"),
    ],
)
def test_brand_names_match(required: str, inventory: str) -> None:
    assert im.match_score(required, inventory) is not None


@pytest.mark.parametrize(
    ("required", "inventory"),
    [("두부", "순두부"), ("김치", "총각김치"), ("우유", "우유식빵"), ("면", "오뚜기 진라면")],
)
def test_confusing_pairs_stay_apart(required: str, inventory: str) -> None:
    assert im.match_score(required, inventory) is None


def test_pantry_staple_golden() -> None:
    rows = INGREDIENT["pantry_staples"]
    assert len(rows) >= 30
    wrong = [(r["name"], im.match_pantry_staple(r["name"])) for r in rows]
    wrong = [(n, got) for (n, got), r in zip(wrong, rows, strict=True) if got != r["expect"]]
    assert wrong == []


def test_dish_type_golden() -> None:
    rows = DISH["titles"]
    assert len(rows) >= 120
    wrong = [
        (r["title"], im.classify_dish_type(r["title"]), r["expect"])
        for r in rows
        if im.classify_dish_type(r["title"]) != r["expect"]
    ]
    assert wrong == []
    kinds = {r["expect"] for r in rows}
    assert kinds <= {d[0] for d in im.rules().dish_types} | {im.rules().dish_type_other}
