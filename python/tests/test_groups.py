"""Юнит-тесты для построения групп повторов и сборки запроса Clojure."""

from __future__ import annotations

from checker.csv_io import Dataset, Record
from checker.groups import build_exact_groups, build_fuzzy_groups, build_request


def make_record(rec_id: int, text: str, label: str) -> Record:
    return Record(id=rec_id, text=text, label=label, raw_row=(text, label))


def test_build_request_ten_record_control_example() -> None:
    dataset = Dataset(
        header=("text", "label"),
        records=(
            make_record(1, "Доставка вовремя", "positive"),
            make_record(2, "Курьер приехал", "positive"),
            make_record(3, "Курьер приехал", "positive"),
            make_record(4, "Ждал неделю", "negative"),
            make_record(5, "Ждал неделю", "positive"),
            make_record(6, "", "negative"),
            make_record(7, "Всё хорошо", "positve"),
            make_record(8, "Ок", "positive"),
            make_record(9, "<b>Отлично!</b> https://", "positive"),
            make_record(10, "курьер приехал!", "positive"),
        ),
    )

    req = build_request(dataset, "rules/extended.json")

    assert req["rules_path"] == "rules/extended.json"
    assert len(req["records"]) == 10
    assert req["records"][5] == {"id": 6, "text": "", "label": "negative"}
    assert req["exact_groups"] == [
        {"row_ids": [2, 3], "count": 2, "distinct_labels": 1, "distinct_texts": 1},
        {"row_ids": [4, 5], "count": 2, "distinct_labels": 2, "distinct_texts": 1},
    ]
    assert req["fuzzy_groups"] == [
        {"row_ids": [2, 3, 10], "count": 3, "distinct_labels": 1, "distinct_texts": 2},
        {"row_ids": [4, 5], "count": 2, "distinct_labels": 2, "distinct_texts": 1},
    ]


def test_empty_text_or_empty_label_excluded_from_groups() -> None:
    records = (
        make_record(1, "", "positive"),
        make_record(2, "", "positive"),
        make_record(3, "Текст", ""),
        make_record(4, "Текст", "positive"),
        make_record(5, "Текст", ""),
    )

    assert build_exact_groups(records) == []
    assert build_fuzzy_groups(records) == []


def test_punctuation_only_records_in_exact_but_not_fuzzy_groups() -> None:
    records = (
        make_record(1, "!!!", "positive"),
        make_record(2, "!!!", "positive"),
        make_record(3, "???", "positive"),
        make_record(4, "👍", "positive"),
    )

    assert build_exact_groups(records) == [
        {"row_ids": [1, 2], "count": 2, "distinct_labels": 1, "distinct_texts": 1},
    ]
    assert build_fuzzy_groups(records) == []


def test_fuzzy_groups_with_emoji_symbols_and_yo_distinction() -> None:
    records = (
        make_record(1, "Отлично", "positive"),
        make_record(2, "отлично! 👍🏻", "negative"),
        make_record(3, "Отлично + ❤️", "positive"),
        make_record(4, "Ёлка", "positive"),
        make_record(5, "Елка", "positive"),
    )

    assert build_exact_groups(records) == []
    assert build_fuzzy_groups(records) == [
        {"row_ids": [1, 2, 3], "count": 3, "distinct_labels": 2, "distinct_texts": 3},
    ]


def test_invalid_labels_participate_in_groups_and_empty_dataset() -> None:
    records = (
        make_record(1, "Всё хорошо", "positve"),
        make_record(2, "Всё хорошо", "positive"),
    )

    assert build_exact_groups(records) == [
        {"row_ids": [1, 2], "count": 2, "distinct_labels": 2, "distinct_texts": 1},
    ]

    empty_req = build_request(Dataset(header=("text", "label"), records=()), "rules/base.json")
    assert empty_req == {
        "rules_path": "rules/base.json",
        "records": [],
        "exact_groups": [],
        "fuzzy_groups": [],
    }
