"""Построение точных и нечётких групп повторов и сборка запроса для Clojure."""

from __future__ import annotations

from collections import defaultdict
from collections.abc import Sequence
from pathlib import Path
from typing import Any

from checker.csv_io import Dataset, Record, simplify_text


def _build_group_entry(records: list[Record]) -> dict[str, Any]:
    return {
        "row_ids": sorted(r.id for r in records),
        "count": len(records),
        "distinct_labels": len({r.label for r in records}),
        "distinct_texts": len({r.text for r in records}),
    }


def build_exact_groups(records: Sequence[Record]) -> list[dict[str, Any]]:
    """Строит точные группы повторов по нормализованному тексту (размер >= 2)."""
    buckets: dict[str, list[Record]] = defaultdict(list)
    for rec in records:
        if rec.text and rec.label:
            buckets[rec.text].append(rec)
    return [_build_group_entry(grp) for grp in buckets.values() if len(grp) >= 2]


def build_fuzzy_groups(records: Sequence[Record]) -> list[dict[str, Any]]:
    """Строит нечёткие группы повторов по упрощённому тексту (размер >= 2)."""
    buckets: dict[str, list[Record]] = defaultdict(list)
    for rec in records:
        if not (rec.text and rec.label):
            continue
        simplified = simplify_text(rec.text)
        if simplified:
            buckets[simplified].append(rec)
    return [_build_group_entry(grp) for grp in buckets.values() if len(grp) >= 2]


def build_request(dataset: Dataset, rules_path: str | Path) -> dict[str, Any]:
    """Собирает словарь JSON-запроса для передачи в модуль Clojure."""
    return {
        "rules_path": str(rules_path),
        "records": [
            {"id": r.id, "text": r.text, "label": r.label}
            for r in dataset.records
        ],
        "exact_groups": build_exact_groups(dataset.records),
        "fuzzy_groups": build_fuzzy_groups(dataset.records),
    }
