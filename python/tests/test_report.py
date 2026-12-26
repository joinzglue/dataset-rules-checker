"""Юнит-тесты сортировки замечаний, записи CSV-отчёта и сводки."""

from __future__ import annotations

from pathlib import Path

from checker.csv_io import Record
from checker.report import format_summary, sort_issues, write_report

REPO_ROOT = Path(__file__).resolve().parents[2]


def test_sort_issues_matches_extended_reference_order() -> None:
    issues = [
        {"code": "class-imbalance", "severity": "warning", "scope": "dataset",
         "class": "negative", "row_ids": [], "message": "Доля класса negative: 22,2%"},
        {"code": "noise-pattern", "severity": "error", "scope": "record",
         "row_ids": [9], "message": "В тексте HTML-теги или ссылки, либо только пунктуация"},
        {"code": "near-duplicate", "severity": "error", "scope": "fuzzy-group",
         "row_ids": [2, 3, 10], "message": "Тексты совпадают без учёта регистра, пунктуации и символов"},
        {"code": "empty-text", "severity": "error", "scope": "record",
         "row_ids": [6], "message": "Текст пуст"},
        {"code": "duplicate", "severity": "error", "scope": "exact-group",
         "row_ids": [2, 3], "message": "Одинаковые тексты и метки"},
        {"code": "too-short", "severity": "error", "scope": "record",
         "row_ids": [8], "message": "Текст короче 3 символов"},
        {"code": "label-conflict", "severity": "warning", "scope": "exact-group",
         "row_ids": [4, 5], "message": "Одинаковый текст, разные метки"},
        {"code": "invalid-label", "severity": "warning", "scope": "record",
         "row_ids": [7], "message": "Метка «positve» вне списка классов"},
        {"code": "class-imbalance", "severity": "warning", "scope": "dataset",
         "class": "alpha", "row_ids": [], "message": "Доля класса alpha: 0,0%"},
    ]

    ordered = sort_issues(issues)

    assert [(i["code"], i["row_ids"], i.get("class")) for i in ordered] == [
        ("duplicate", [2, 3], None),
        ("near-duplicate", [2, 3, 10], None),
        ("label-conflict", [4, 5], None),
        ("empty-text", [6], None),
        ("invalid-label", [7], None),
        ("too-short", [8], None),
        ("noise-pattern", [9], None),
        ("class-imbalance", [], "alpha"),
        ("class-imbalance", [], "negative"),
    ]


def test_write_report_matches_base_reference_file(tmp_path: Path) -> None:
    issues = [
        {"code": "empty-text", "severity": "error", "scope": "record",
         "row_ids": [6], "message": "Текст пуст"},
        {"code": "label-conflict", "severity": "warning", "scope": "exact-group",
         "row_ids": [4, 5], "message": "Одинаковый текст, разные метки"},
        {"code": "duplicate", "severity": "error", "scope": "exact-group",
         "row_ids": [2, 3], "message": "Одинаковые тексты и метки"},
    ]
    out_file = tmp_path / "nested" / "report.csv"

    write_report(out_file, issues)

    actual = out_file.read_text(encoding="utf-8")
    expected = (REPO_ROOT / "examples" / "expected_report_base.csv").read_text(encoding="utf-8")
    assert actual == expected


def test_write_report_empty_issues_writes_header_only(tmp_path: Path) -> None:
    out_file = tmp_path / "empty_report.csv"

    write_report(out_file, [])

    assert out_file.read_text(encoding="utf-8") == "code,severity,row_ids,message\n"


def test_format_summary_with_classes_invalid_and_empty_dataset() -> None:
    stats = {
        "total": 10,
        "label_counts": {"positive": 7, "negative": 2, "positve": 1},
        "issue_counts": {"duplicate": 1, "empty-text": 1, "class-imbalance": 1},
    }
    text = format_summary(stats, classes=["positive", "negative"])

    assert "positive" in text and "7 (70,0 %)" in text
    assert "negative" in text and "2 (20,0 %)" in text
    assert "invalid" in text and "1 (10,0 %)" in text
    assert "Всего записей" in text and "10" in text
    assert "Проценты указаны от общего числа записей" in text
    assert "Всего" in text and "3" in text
    assert "После очистки" not in text


def test_format_summary_without_classes_and_zero_total() -> None:
    base_stats = {
        "total": 2,
        "label_counts": {"positive": 1, "": 1},
        "issue_counts": {},
    }
    base_text = format_summary(base_stats, classes=None)
    assert "(пусто)" in base_text and "1 (50,0 %)" in base_text
    assert "positive" in base_text
    assert "invalid" not in base_text

    zero_text = format_summary({"total": 0, "label_counts": {}, "issue_counts": {}}, classes=["positive"])
    assert "0 (0,0 %)" in zero_text
    assert "Всего записей" in zero_text


def test_format_summary_with_cleaned_records_matches_reference() -> None:
    stats = {
        "total": 10,
        "label_counts": {"positive": 7, "negative": 2, "positve": 1},
        "issue_counts": {
            "duplicate": 1,
            "near-duplicate": 1,
            "label-conflict": 1,
            "empty-text": 1,
            "invalid-label": 1,
            "too-short": 1,
            "noise-pattern": 1,
            "class-imbalance": 1,
        },
    }
    cleaned = [
        Record(1, "Доставка вовремя", "positive", ("Доставка вовремя", "positive")),
        Record(2, "Курьер приехал", "positive", ("Курьер приехал", "positive")),
        Record(4, "Ждал неделю", "negative", ("Ждал неделю", "negative")),
        Record(5, "Ждал неделю", "positive", ("Ждал неделю", "positive")),
        Record(7, "Всё хорошо", "positve", ("Всё хорошо", "positve")),
    ]

    text = format_summary(stats, classes=["positive", "negative"], cleaned_records=cleaned)

    assert "После очистки" in text
    assert "7 (70,0 %)" in text and "3 (60,0 %)" in text
    assert "2 (20,0 %)" in text and "1 (20,0 %)" in text
    assert "1 (10,0 %)" in text and "1 (20,0 %)" in text
    assert "Всего записей" in text and "| 10" in text and "| 5" in text
    assert "Всего" in text and "| 8" in text


def test_format_summary_cleaned_without_classes_and_all_removed() -> None:
    stats = {
        "total": 2,
        "label_counts": {"positive": 1, "negative": 1},
        "issue_counts": {"empty-text": 1},
    }
    cleaned_one = [Record(1, "Ок", "positive", ("Ок", "positive"))]
    text = format_summary(stats, classes=None, cleaned_records=cleaned_one)
    assert "После очистки" in text
    assert "1 (100,0 %)" in text
    assert "0 (0,0 %)" in text

    text_empty = format_summary(stats, classes=["positive", "negative"], cleaned_records=[])
    assert "0 (0,0 %)" in text_empty
    assert "| 0" in text_empty
