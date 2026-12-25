"""Тесты для модуля чтения и нормализации CSV."""
from __future__ import annotations
from pathlib import Path
import pytest
from checker.csv_io import (
    CsvInputError,
    Dataset,
    Record,
    normalize_label,
    normalize_text,
    read_dataset,
    simplify_text,
)

def write_csv(tmp_path: Path, name: str, content: str, encoding: str = "utf-8") -> Path:
    path = tmp_path / name
    path.write_text(content, encoding=encoding, newline="")
    return path

def test_normalize_text_spaces_newlines_and_nfc() -> None:
    decomposed_yo = "е\u0308"
    assert normalize_text(f"  Всё   хорошо!\n\t{decomposed_yo}  ") == "Всё хорошо! ё"
    assert normalize_text("   \t\r\n  ") == ""
    assert normalize_text("") == ""

def test_normalize_label_strips_edges_keeps_case_and_nfc() -> None:
    decomposed_yo = "е\u0308"
    assert normalize_label("  Positive  ") == "Positive"
    assert normalize_label(f"  {decomposed_yo}  ") == "ё"
    assert normalize_label("  multi  word  ") == "multi  word"
    assert normalize_label("   ") == ""

def test_read_dataset_basic_extra_columns_and_order(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "basic.csv",
        "source,label,extra,text\n"
        "web, positive ,42,  Доставка   вовремя \n"
        "app,negative,99,Ждал неделю\n",
    )

    dataset = read_dataset(path)

    assert dataset == Dataset(
        header=("source", "label", "extra", "text"),
        records=(
            Record(
                id=1,
                text="Доставка вовремя",
                label="positive",
                raw_row=("web", " positive ", "42", "  Доставка   вовремя "),
            ),
            Record(
                id=2,
                text="Ждал неделю",
                label="negative",
                raw_row=("app", "negative", "99", "Ждал неделю"),
            ),
        ),
    )

def test_read_dataset_utf8_bom(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "bom.csv",
        "text,label\nКурьер приехал,positive\n",
        encoding="utf-8-sig",
    )

    dataset = read_dataset(path)

    assert dataset.header == ("text", "label")
    assert len(dataset.records) == 1
    assert dataset.records[0].id == 1
    assert dataset.records[0].text == "Курьер приехал"
    assert dataset.records[0].label == "positive"

def test_read_dataset_quotes_commas_and_multiline_cell(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "quoted.csv",
        'text,label\n'
        '"Товар ""отличный"",\nпривезли быстро!",positive\n'
        'Вторая запись,negative\n',
    )

    dataset = read_dataset(path)

    assert len(dataset.records) == 2
    assert dataset.records[0].id == 1
    assert dataset.records[0].text == 'Товар "отличный", привезли быстро!'
    assert dataset.records[0].raw_row == ('Товар "отличный",\nпривезли быстро!', "positive")
    assert dataset.records[1].id == 2
    assert dataset.records[1].text == "Вторая запись"

def test_read_dataset_nfc_in_text_and_label(tmp_path: Path) -> None:
    decomposed_text = "Все\u0308 хорошо"
    decomposed_label = "положительныи\u0306"
    path = write_csv(
        tmp_path,
        "nfc.csv",
        f"text,label\n{decomposed_text},{decomposed_label}\n",
    )

    dataset = read_dataset(path)

    assert dataset.records[0].text == "Всё хорошо"
    assert dataset.records[0].label == "положительный"

def test_read_dataset_empty_fields_and_whitespace_fields(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "empty_fields.csv",
        "text,label\n"
        ",negative\n"
        "   ,   \n"
        "Текст,\n",
    )

    dataset = read_dataset(path)

    assert [(r.id, r.text, r.label) for r in dataset.records] == [
        (1, "", "negative"),
        (2, "", ""),
        (3, "Текст", ""),
    ]

def test_read_dataset_header_only_is_valid(tmp_path: Path) -> None:
    path = write_csv(tmp_path, "header_only.csv", "text,label\n")

    dataset = read_dataset(path)

    assert dataset.header == ("text", "label")
    assert dataset.records == ()

def test_read_dataset_empty_file_raises(tmp_path: Path) -> None:
    path = write_csv(tmp_path, "empty.csv", "")

    with pytest.raises(CsvInputError, match="пуст"):
        read_dataset(path)

def test_read_dataset_bom_only_raises(tmp_path: Path) -> None:
    path = tmp_path / "bom_only.csv"
    path.write_bytes(b"\xef\xbb\xbf")

    with pytest.raises(CsvInputError, match="пуст"):
        read_dataset(path)

@pytest.mark.parametrize(
    ("header", "missing_col"),
    [
        ("body,label\n", "text"),
        ("text,category\n", "label"),
    ],
)

def test_read_dataset_missing_required_column(
    tmp_path: Path, header: str, missing_col: str
) -> None:
    path = write_csv(tmp_path, "missing.csv", header + "a,b\n")

    with pytest.raises(CsvInputError, match=missing_col):
        read_dataset(path)

@pytest.mark.parametrize(
    ("header", "dup_col"),
    [
        ("text,label,text\n", "text"),
        ("text,label,label\n", "label"),
    ],
)

def test_read_dataset_duplicate_required_column(
    tmp_path: Path, header: str, dup_col: str
) -> None:
    path = write_csv(tmp_path, "dup.csv", header + "a,b,c\n")

    with pytest.raises(CsvInputError, match=dup_col):
        read_dataset(path)

def test_read_dataset_invalid_utf8_raises(tmp_path: Path) -> None:
    path = tmp_path / "cp1251.csv"
    path.write_bytes("text,label\nПривет,positive\n".encode("cp1251"))

    with pytest.raises(CsvInputError, match="UTF-8"):
        read_dataset(path)

@pytest.mark.parametrize(
    "bad_row",
    [
        "только одно поле\n",
        "раз,два,три\n",
        "\n",
    ],
)

def test_read_dataset_wrong_field_count_raises(tmp_path: Path, bad_row: str) -> None:
    path = write_csv(
        tmp_path,
        "bad_fields.csv",
        "text,label\nНормальная строка,positive\n" + bad_row,
    )

    with pytest.raises(CsvInputError, match="Запись 2"):
        read_dataset(path)

def test_read_dataset_missing_file_raises(tmp_path: Path) -> None:
    with pytest.raises(CsvInputError, match="Не удалось прочитать"):
        read_dataset(tmp_path / "does_not_exist.csv")

def test_normalize_text_nbsp_and_preserves_case_punct_emoji_yo() -> None:
    raw = "  <b>Отлично!</b>\u00a0👍  Ёлка и елка  "
    assert normalize_text(raw) == "<b>Отлично!</b> 👍 Ёлка и елка"
    assert normalize_text("ё") != normalize_text("е")

def test_read_dataset_crlf_and_no_trailing_newline(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "crlf.csv",
        'text,label\r\n"Первая\r\nстрока",positive\r\nПоследняя без переноса,negative',
    )

    dataset = read_dataset(path)

    assert len(dataset.records) == 2
    assert dataset.records[0].text == "Первая строка"
    assert dataset.records[0].raw_row == ("Первая\r\nстрока", "positive")
    assert dataset.records[1].text == "Последняя без переноса"
    assert dataset.records[1].label == "negative"

def test_read_dataset_duplicate_extra_column_is_allowed(tmp_path: Path) -> None:
    path = write_csv(
        tmp_path,
        "dup_extra.csv",
        "id,text,label,id\n1,Привет,positive,extra\n",
    )

    dataset = read_dataset(path)

    assert dataset.header == ("id", "text", "label", "id")
    assert dataset.records[0].raw_row == ("1", "Привет", "positive", "extra")
    assert dataset.records[0].text == "Привет"
    assert dataset.records[0].label == "positive"

@pytest.mark.parametrize(
    "content",
    [
        "Text,label\nПривет,positive\n",
        "text, label\nПривет,positive\n",
        "text;label\nПривет;positive\n",
    ],
)

def test_read_dataset_strict_header_names_and_semicolon_delimiter(
    tmp_path: Path, content: str
) -> None:
    path = write_csv(tmp_path, "bad_header.csv", content)

    with pytest.raises(CsvInputError, match="отсутствует обязательная колонка"):
        read_dataset(path)

@pytest.mark.parametrize(
    "content",
    [
        '"text"bad,label\nПривет,positive\n',
        'text,label\n"привет"мир,positive\n',
        'text,label\n"незакрытая,positive\n',
        'text,label\nПривет,"незакрытая\n',
    ],
)
def test_read_dataset_malformed_quotes_raise(tmp_path: Path, content: str) -> None:
    path = write_csv(tmp_path, "bad_quotes.csv", content)

    with pytest.raises(CsvInputError, match="Ошибка разбора CSV"):
        read_dataset(path)

def test_read_dataset_directory_path_raises(tmp_path: Path) -> None:
    with pytest.raises(CsvInputError, match="Не удалось прочитать"):
        read_dataset(tmp_path)


def test_simplify_text_case_punctuation_symbols_emoji_and_yo() -> None:
    assert simplify_text("Курьер приехал!") == "курьер приехал"
    assert simplify_text("<b>Отлично!</b> https://") == "bотличноb https"
    assert simplify_text("Отлично! 👍🏻 + = $100") == "отлично 100"
    assert simplify_text("Семья 👨‍👩‍👧 и сердце ❤️") == "семья и сердце"
    assert simplify_text("!!! +++ 👍") == ""
    assert simplify_text("Ёлка") == "ёлка"
    assert simplify_text("Елка") == "елка"
    assert simplify_text("Ёлка") != simplify_text("Елка")
