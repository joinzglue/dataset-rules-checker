"""Чтение, проверка и нормализация входных CSV-датасетов."""

from __future__ import annotations
import csv
import unicodedata
from dataclasses import dataclass
from pathlib import Path

class CsvInputError(ValueError):
    """Ошибка формата или чтения входного CSV-файла"""

@dataclass(frozen=True)
class Record:
    """Одна запись датасета после базовой нормализации"""

    id: int
    text: str
    label: str
    raw_row: tuple[str, ...]

@dataclass(frozen=True)
class Dataset:
    """Прочитанный CSV-датасет с исходным заголовком и списком записей"""

    header: tuple[str, ...]
    records: tuple[Record, ...]

def normalize_text(value: str) -> str:
    """Приводит текст к NFC, убирает пробелы по краям и сжимает пробелы внутри"""
    nfc = unicodedata.normalize("NFC", value)
    return " ".join(nfc.split())

def normalize_label(value: str) -> str:
    """Приводит метку к NFC и удаляет пробелы по краям (регистр сохраняется)"""
    return unicodedata.normalize("NFC", value).strip()


_EMOJI_CONTROL_CHARS = frozenset({"\u200d", "\ufe0e", "\ufe0f"})


def simplify_text(normalized_text: str) -> str:
    """Упрощает нормализованный текст для поиска нечётких повторов."""
    lowered = normalized_text.lower()
    filtered = "".join(
        ch
        for ch in lowered
        if ch not in _EMOJI_CONTROL_CHARS
        and unicodedata.category(ch)[0] not in ("P", "S")
    )
    return " ".join(filtered.split())

def read_dataset(path: str | Path) -> Dataset:
    """Читает и проверяет CSV-файл"""
    csv_path = Path(path)
    try:
        with csv_path.open("r", encoding="utf-8-sig", newline="") as f:
            reader = csv.reader(f, delimiter=",", strict=True)
            try:
                header_row = next(reader, None)
            except csv.Error as exc:
                raise CsvInputError(f"Ошибка разбора CSV в заголовке: {exc}") from exc

            if header_row is None:
                raise CsvInputError("Входной CSV-файл пуст: отсутствует строка заголовка.")

            text_indices = [i for i, col in enumerate(header_row) if col == "text"]
            label_indices = [i for i, col in enumerate(header_row) if col == "label"]

            if not text_indices:
                raise CsvInputError("В заголовке CSV отсутствует обязательная колонка 'text'.")
            if len(text_indices) > 1:
                raise CsvInputError("Колонка 'text' встречается в заголовке CSV несколько раз.")
            if not label_indices:
                raise CsvInputError("В заголовке CSV отсутствует обязательная колонка 'label'.")
            if len(label_indices) > 1:
                raise CsvInputError("Колонка 'label' встречается в заголовке CSV несколько раз.")

            text_idx = text_indices[0]
            label_idx = label_indices[0]
            expected_cols = len(header_row)

            records: list[Record] = []
            record_id = 0
            try:
                for row in reader:
                    record_id += 1
                    if len(row) != expected_cols:
                        raise CsvInputError(
                            f"Запись {record_id}: ожидалось {expected_cols} полей, "
                            f"получено {len(row)}."
                        )
                    records.append(
                        Record(
                            id=record_id,
                            text=normalize_text(row[text_idx]),
                            label=normalize_label(row[label_idx]),
                            raw_row=tuple(row),
                        )
                    )
            except csv.Error as exc:
                raise CsvInputError(f"Ошибка разбора CSV (запись {record_id + 1}): {exc}") from exc

    except UnicodeDecodeError as exc:
        raise CsvInputError(f"Входной файл '{csv_path}' не является корректным UTF-8: {exc}") from exc
    except OSError as exc:
        raise CsvInputError(f"Не удалось прочитать входной файл '{csv_path}': {exc}") from exc

    return Dataset(header=tuple(header_row), records=tuple(records))
