#!/usr/bin/env python3
"""Sincronizează catalogul de stiluri cu exemplele oficiale de prompturi Google.

Sursa este documentația publică Google AI Studio, livrată integral într-un singur
fișier (`llms-full.txt`). Secțiunea `Prompting guide and strategies` conține
exemplele oficiale de prompturi (fotorealist, sticker, text, produs, minimalist,
bandă desenată etc.). Fiecare exemplu devine un stil `google_<id>` în
`app.jobs.styles`, generat între marcajele `# >>> styles-catalog:google >>>` din
`application.yml`, ca lista să se actualizeze singură când Google publică un
exemplu nou.

Stilurile scrise de mână (restul catalogului) nu sunt atinse: scriptul rescrie
doar blocul dintre marcaje.

Utilizare:
    python3 backend/scripts/sync-google-styles.py            # actualizează catalogul
    python3 backend/scripts/sync-google-styles.py --check    # cod 1 dacă ar fi modificări
    python3 backend/scripts/sync-google-styles.py --source ./llms-full.txt   # offline
"""

from __future__ import annotations

import argparse
import os
import re
import sys
import textwrap
import urllib.request
from pathlib import Path

SOURCE_URL = "https://aistudio.google.com/llms-full.txt"
CATALOG_URL = "https://aistudio.google.com/docs/image-generation#prompt-guide"

APPLICATION_YML = Path(__file__).resolve().parents[1] / "src/main/resources/application.yml"

START_MARKER = "      # >>> styles-catalog:google >>>"
END_MARKER = "      # <<< styles-catalog:google <<<"

# Exemplul „Grounding with Google Search” cere instrumentul de căutare în aceeași
# cerere, pe care endpoint-ul de imagine nu îl trimite: stilul ar produce o poză
# inventată în loc de un rezultat bazat pe căutare, deci rămâne în afara catalogului.
SKIP_SECTION_IDS = {"grounding-with-search"}

ANATOMY_RULE = (
    "Keep the subject exactly as photographed — same pose, same framing and the same "
    "number of heads, ears, arms, legs, paws and tails; never add, merge or duplicate "
    "limbs, fingers or body parts."
)
NO_TEXT_RULE = "Do not render any text, letters, numbers or watermark."
EXACT_TEXT_RULE = (
    "Any lettering must match the brief exactly and be spelled correctly; do not add "
    "other words, extra labels or a watermark."
)

PROMPT_WIDTH = 86
PROMPT_INDENT = " " * 10


def fetch_document(source: str | None) -> str:
    """Citește documentația dintr-un fișier local sau de la URL-ul public."""
    if source:
        return Path(source).read_text(encoding="utf-8", errors="replace")
    request = urllib.request.Request(SOURCE_URL, headers={"User-Agent": "toonmint-style-sync"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8", errors="replace")


def prompt_guide_section(document: str) -> str:
    """Izolează secțiunea cu exemplele de generare din documentație."""
    try:
        start = document.index("## Prompting guide and strategies")
    except ValueError:
        raise SystemExit("secțiunea 'Prompting guide and strategies' lipsește din documentație")
    try:
        end = document.index("### Prompts for editing images", start)
    except ValueError:
        end = len(document)
    return document[start:end]


def first_code_block(section: str, label: str) -> str | None:
    """Extrage conținutul primului bloc de cod de sub `{% tab label="<label>" %}`."""
    marker = f'{{% tab label="{label}" %}}'
    position = section.find(marker)
    if position < 0:
        return None
    fence = section.find("```", position)
    if fence < 0:
        return None
    body_start = section.find("\n", fence)
    body_end = section.find("```", body_start)
    if body_start < 0 or body_end < 0:
        return None
    return " ".join(section[body_start:body_end].split())


SECTION_PATTERN = re.compile(r"\n#### (?P<title>[^\n]+)")
SECTION_ID_PATTERN = re.compile(r'\{% id="(?P<id>[^"]+)" %\}')


def slug(value: str) -> str:
    """Transformă un titlu într-un identificator stabil, folosit în URL-ul previzualizării."""
    cleaned = re.sub(r"[^a-z0-9]+", "-", value.lower()).strip("-")
    return re.sub(r"-{2,}", "-", cleaned)


def short_label(title: str) -> str:
    """Eticheta din UI: titlul fără numerotare și fără parantezele explicative."""
    without_number = re.sub(r"^\d+\.\s*", "", title).strip()
    without_annotations = SECTION_ID_PATTERN.sub("", without_number).strip()
    without_parenthesis = re.sub(r"\s*\([^)]*\)\s*$", "", without_annotations).strip()
    label = without_parenthesis or without_annotations
    return label[:1].upper() + label[1:]


def sanitize_template(template: str) -> str:
    """Scoate parantezele pătrate din șabloanele cu locuri goale."""
    return " ".join(re.sub(r"\[([^\]]*)\]", r"\1", template).split())


def build_prompt(title: str, brief: str, template: bool) -> str:
    """Compune promptul de stil pornind de la exemplul oficial al Google.

    Se preferă promptul-exemplu concret din documentație: șabloanele cu locuri
    goale („[style] of a [subject]…”) nu ajută un model image-to-image.
    """
    if template:
        brief = sanitize_template(brief)
    mentions_text = "text" in brief.lower() or "logo" in brief.lower()
    return " ".join(
        (
            f"Restyle the uploaded photo in the visual language of Google AI Studio's "
            f'official image-prompt example "{title}".',
            f"Reference from the guide: {brief}",
            "Recreate that look for the uploaded subject instead of the example's "
            "subject: keep the same subject, pose, viewpoint and framing.",
            ANATOMY_RULE,
            EXACT_TEXT_RULE if mentions_text else NO_TEXT_RULE,
        )
    )


def parse_examples(document: str) -> list[dict[str, str]]:
    """Întoarce exemplele oficiale, în ordinea din documentație."""
    section = prompt_guide_section(document)
    matches = list(SECTION_PATTERN.finditer(section))
    examples: list[dict[str, str]] = []
    for index, match in enumerate(matches):
        title = match.group("title").strip()
        body_end = matches[index + 1].start() if index + 1 < len(matches) else len(section)
        body = section[match.end():body_end]
        identifier = SECTION_ID_PATTERN.search(title)
        section_id = identifier.group("id") if identifier else slug(SECTION_ID_PATTERN.sub("", title))
        if section_id in SKIP_SECTION_IDS:
            continue
        brief = first_code_block(body, "Prompt") or first_code_block(body, "Template")
        if not brief:
            continue
        is_template = first_code_block(body, "Prompt") is None
        clean_title = SECTION_ID_PATTERN.sub("", title).strip()
        examples.append(
            {
                "id": "google_" + section_id,
                "label": short_label(clean_title),
                "prompt": build_prompt(clean_title, brief, is_template),
            }
        )
    return examples


def render_entry(example: dict[str, str]) -> str:
    """Scrie o intrare YAML în același stil cu restul catalogului."""
    body = textwrap.fill(
        " ".join(example["prompt"].split()),
        width=PROMPT_WIDTH,
        initial_indent=PROMPT_INDENT,
        subsequent_indent=PROMPT_INDENT,
        break_on_hyphens=False,
        break_long_words=False,
    )
    return (
        f"      {example['id']}:\n"
        f"        label: {example['label']}\n"
        f"        prompt: >-\n"
        f"{body}\n"
    )


def render_block(examples: list[dict[str, str]]) -> str:
    """Blocul generat, inclusiv marcajele și explicația pentru cine îl editează."""
    header = (
        f"{START_MARKER} generated by backend/scripts/sync-google-styles.py\n"
        f"      # Exemple oficiale Google AI Studio ({CATALOG_URL}). Nu edita manual:\n"
        f"      # rulează scriptul (sau workflow-ul styles-sync) ca să le actualizezi.\n"
    )
    return header + "".join(render_entry(example) for example in examples) + END_MARKER + "\n"


def replace_block(document: str, block: str) -> str:
    """Înlocuiește doar blocul generat, lăsând stilurile scrise de mână neatinse."""
    start = document.find(START_MARKER)
    end = document.find(END_MARKER)
    if start < 0 or end < 0 or end < start:
        raise SystemExit(
            "marcajele styles-catalog:google lipsesc din application.yml; "
            "adaugă-le în interiorul secțiunii app.jobs.styles"
        )
    end += len(END_MARKER)
    if document[end:end + 1] == "\n":
        end += 1
    return document[:start] + block + document[end:]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", help="fișier local cu documentația (implicit: URL-ul public)")
    parser.add_argument("--check", action="store_true", help="nu scrie nimic; cod 1 dacă ar fi modificări")
    args = parser.parse_args()

    document = fetch_document(args.source or os.environ.get("GOOGLE_DOCS_FILE"))
    examples = parse_examples(document)
    if not examples:
        raise SystemExit("nu am găsit niciun exemplu de prompt în documentație")

    current = APPLICATION_YML.read_text(encoding="utf-8")
    updated = replace_block(current, render_block(examples))

    added = [example["id"] for example in examples if f"      {example['id']}:" not in current]
    if args.check:
        if updated != current:
            print("catalogul de stiluri Google nu este la zi; rulează scriptul", file=sys.stderr)
            return 1
        print(f"catalogul este la zi ({len(examples)} exemple Google)")
        return 0
    if updated == current:
        print(f"catalogul este deja la zi ({len(examples)} exemple Google)")
        return 0

    APPLICATION_YML.write_text(updated, encoding="utf-8")
    print(f"am actualizat catalogul: {len(examples)} exemple Google, {len(added)} noi")
    for style_id in added:
        print(f"  + {style_id}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
