"""Юнит-тесты двухшаговой автоочистки и записи очищенного CSV."""

from __future__ import annotations

import csv
from pathlib import Path

from checker.cleaner import clean_records, write_cleaned_csv
from checker.csv_io import Dataset, Record


def make_record(
    rec_id: int,
    text: str,
    label: str,
    raw_row: tuple[str, ...] | None = None,
) -> Record:
    return Record(
        id=rec_id,
        text=text,
        label=label,
        raw_row=raw_row if raw_row is not None else (text, label),
    )


def test_clean_records_ten_record_control_example() -> None:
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
    issues = [
        {"code": "duplicate", "severity": "error", "scope": "exact-group", "row_ids": [2, 3]},
        {"code": "near-duplicate", "severity": "error", "scope": "fuzzy-group", "row_ids": [2, 3, 10]},
        {"code": "label-conflict", "severity": "warning", "scope": "exact-group", "row_ids": [4, 5]},
        {"code": "empty-text", "severity": "error", "scope": "record", "row_ids": [6]},
        {"code": "invalid-label", "severity": "warning", "scope": "record", "row_ids": [7]},
        {"code": "too-short", "severity": "error", "scope": "record", "row_ids": [8]},
        {"code": "noise-pattern", "severity": "error", "scope": "record", "row_ids": [9]},
        {"code": "class-imbalance", "severity": "warning", "scope": "dataset", "class": "negative", "row_ids": []},
    ]

    cleaned = clean_records(dataset, issues)

    assert [r.id for r in cleaned] == [1, 2, 4, 5, 7]


def test_clean_records_step2_keeps_first_surviving_after_step1() -> None:
    dataset = Dataset(
        header=("text", "label"),
        records=(
            make_record(1, "<b>Привет!</b>", "positive"),
            make_record(2, "Привет", "positive"),
            make_record(3, "привет!", "positive"),
        ),
    )
    issues = [
        {"code": "noise-pattern", "severity": "error", "scope": "record", "row_ids": [1]},
        {"code": "near-duplicate", "severity": "error", "scope": "fuzzy-group", "row_ids": [1, 2, 3]},
    ]

    cleaned = clean_records(dataset, issues)

    # Запись 1 удалена на шаге 1 -> среди оставшихся [2, 3] сохраняется 2, удаляется 3
    assert [r.id for r in cleaned] == [2]


def test_clean_records_single_survivor_in_duplicate_group_is_kept() -> None:
    dataset = Dataset(
        header=("text", "label"),
        records=(
            make_record(1, "Ок", "positive"),
            make_record(2, "Ок", "positive"),
        ),
    )
    issues = [
        {"code": "too-short", "severity": "error", "scope": "record", "row_ids": [1]},
        {"code": "duplicate", "severity": "error", "scope": "exact-group", "row_ids": [1, 2]},
    ]

    cleaned = clean_records(dataset, issues)

    assert [r.id for r in cleaned] == [2]


def test_clean_records_warnings_and_dataset_issues_never_remove() -> None:
    dataset = Dataset(
        header=("text", "label"),
        records=(
            make_record(1, "<b>Ок</b>", "typo"),
            make_record(2, "<b>Ок</b>", "other"),
        ),
    )
    issues = [
        {"code": "invalid-label", "severity": "warning", "scope": "record", "row_ids": [1]},
        {"code": "too-short", "severity": "warning", "scope": "record", "row_ids": [1]},
        {"code": "noise-pattern", "severity": "warning", "scope": "record", "row_ids": [1]},
        {"code": "label-conflict", "severity": "warning", "scope": "exact-group", "row_ids": [1, 2]},
        {"code": "near-label-conflict", "severity": "warning", "scope": "fuzzy-group", "row_ids": [1, 2]},
        {"code": "class-imbalance", "severity": "warning", "scope": "dataset", "class": "positive", "row_ids": []},
        {"code": "custom-ds", "severity": "error", "scope": "dataset", "class": "positive", "row_ids": [1]},
    ]

    cleaned = clean_records(dataset, issues)

    assert [r.id for r in cleaned] == [1, 2]


def test_write_cleaned_csv_preserves_raw_rows_extra_columns_and_order(tmp_path: Path) -> None:
    header = ("source", "text", "label", "note")
    records = [
        make_record(1, "Привет, мир", "positive", ("web", '  Привет,\n"мир"  ', " positive ", "keep")),
        make_record(3, "Всё хорошо", "positve", ("app", "Всё хорошо", "positve", "")),
    ]
    out_file = tmp_path / "out" / "cleaned.csv"

    write_cleaned_csv(out_file, header, records)

    with out_file.open("r", encoding="utf-8", newline="") as f:
        rows = list(csv.reader(f, delimiter=",", strict=True))

    assert rows == [
        ["source", "text", "label", "note"],
        ["web", '  Привет,\n"мир"  ', " positive ", "keep"],
        ["app", "Всё хорошо", "positve", ""],
    ]


def test_write_cleaned_csv_empty_records_writes_header_only(tmp_path: Path) -> None:
    out_file = tmp_path / "empty_cleaned.csv"

    write_cleaned_csv(out_file, ("text", "label"), [])

    assert out_file.read_text(encoding="utf-8") == "text,label\n"
