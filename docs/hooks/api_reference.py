"""Writes the tables of the API reference from the file that the server uses for /api/openapi.json."""

import json
from pathlib import Path

PAGE = "10-api-reference.md"
MARKER = "<!-- operations -->"
OPERATIONS = Path(__file__).parents[2] / "server/application/src/main/resources/openapi/operations.json"


def on_page_markdown(markdown, page, **_):
    if page.file.src_uri != PAGE:
        return markdown
    groups = json.loads(OPERATIONS.read_text(encoding="utf-8"))["groups"]
    return markdown.replace(MARKER, "\n\n".join(write_group(name, entries) for name, entries in groups.items()))


def on_serve(server, **_):
    server.watch(str(OPERATIONS))


def write_group(name, entries):
    rows = [f"| `{key}` | {describe(operation)} |" for key, operation in entries.items()]
    return "\n".join([f"## {name}", "", "| Request | What it does |", "|---|---|", *rows])


def describe(operation):
    lines = [operation["summary"] + "."]
    for field, label in (("body", "Send"), ("response", "Response")):
        if field in operation:
            lines.append(f"{label}: {write_type(operation[field])}")
    parameters = [f"`{name}` ({text.split(': ')[0]}): {text.split(': ', 1)[1]}" for name, text in operation.get("query", {}).items()]
    if "queryModel" in operation:
        parameters.append(f"The fields of {write_type(operation['queryModel'])}")
    if parameters:
        lines.append("Parameters:<br>" + "<br>".join(parameters))
    return "<br>".join(lines)


def write_type(name):
    """Without packages, which only the server needs."""
    if "/" in name:
        return f"`{name}`"
    names = [part.replace("$", ".") for part in name.split(" | ")]
    return " or ".join(f"`{without_package(part)}`" for part in names)


def without_package(name):
    start, bracket, content = name.partition("<")
    if bracket:
        return f"{start}<{without_package(content)}"
    parts = name.split(".")
    while len(parts) > 1 and parts[0].islower():
        parts.pop(0)
    return ".".join(parts)
