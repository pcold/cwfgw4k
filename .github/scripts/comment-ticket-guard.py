#!/usr/bin/env python3

import os
import re
import sys
from pathlib import Path

TICKET = re.compile(r"\bCWF-[0-9]+\b")
SKIP_DIRS = {"build", "node_modules", "dist", "coverage", ".git"}
JS_EXTS = {".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs"}
JS_REGEX_KEYWORDS = {
    "return",
    "throw",
    "case",
    "else",
    "typeof",
    "void",
    "delete",
    "in",
    "of",
    "instanceof",
    "yield",
    "await",
    "new",
    "do",
}
COMMENT_MSG = "ticket id in a comment"


class Cursor:
    def __init__(self, text: str) -> None:
        self.text = text
        self.n = len(text)
        self.i = 0
        self.line = 1

    def peek(self, k: int = 0) -> str:
        j = self.i + k
        if j < 0 or j >= self.n:
            return ""
        return self.text[j]

    def starts(self, token: str) -> bool:
        return self.text.startswith(token, self.i)

    def advance(self, count: int = 1) -> None:
        for _ in range(count):
            if self.i >= self.n:
                return
            if self.text[self.i] == "\n":
                self.line += 1
            self.i += 1

    def holds(self, chars: str, offset: int = 0) -> bool:
        ch = self.peek(offset)
        return ch != "" and ch in chars

    def rejects(self, chars: str) -> bool:
        ch = self.peek()
        return ch != "" and ch not in chars


def ticket_findings(rel: str, start_line: int, text: str) -> list[tuple[str, int, str]]:
    findings = []
    for match in TICKET.finditer(text):
        line = start_line + text.count("\n", 0, match.start())
        findings.append((rel, line, COMMENT_MSG))
    return findings


def take_until_eol(c: Cursor, rel: str, opener: int) -> list[tuple[str, int, str]]:
    start = c.line
    c.advance(opener)
    begin = c.i
    while c.i < c.n and c.peek() != "\n":
        c.advance()
    return ticket_findings(rel, start, c.text[begin : c.i])


def take_block(c: Cursor, rel: str) -> list[tuple[str, int, str]]:
    start = c.line
    c.advance(2)
    begin = c.i
    while c.i < c.n and not c.starts("*/"):
        c.advance()
    text = c.text[begin : c.i]
    if c.starts("*/"):
        c.advance(2)
    return ticket_findings(rel, start, text)


def is_ident_start(ch: str) -> bool:
    return ch == "_" or ch.isalpha()


def is_ident_part(ch: str) -> bool:
    return ch == "_" or ch.isalnum()


def kotlin_escape(c: Cursor) -> str:
    c.advance()
    ch = c.peek()
    c.advance()
    return {
        "n": "\n",
        "t": "\t",
        "r": "\r",
        '"': '"',
        "\\": "\\",
        "'": "'",
        "$": "$",
    }.get(ch, ch)


def scan_kotlin_code(c: Cursor, findings: list, rel: str, until_brace: bool) -> None:
    braces = 0
    while c.i < c.n:
        if c.starts('"""') or c.peek() == '"':
            read_kotlin_string(c, findings, rel)
            continue
        if c.peek() == "'":
            skip_kotlin_char(c)
            continue
        if c.starts("//"):
            findings.extend(take_until_eol(c, rel, 2))
            continue
        if c.starts("/*"):
            findings.extend(take_block(c, rel))
            continue
        ch = c.peek()
        if ch == "{":
            braces += 1
            c.advance()
            continue
        if ch == "}":
            if until_brace and braces == 0:
                c.advance()
                return
            if braces:
                braces -= 1
            c.advance()
            continue
        c.advance()


def read_kotlin_string(c: Cursor, findings: list, rel: str) -> None:
    triple = c.starts('"""')
    c.advance(3 if triple else 1)
    while c.i < c.n:
        if not triple and c.peek() == "\\":
            kotlin_escape(c)
            continue
        if c.starts("${"):
            c.advance(2)
            scan_kotlin_code(c, findings, rel, until_brace=True)
            continue
        if c.peek() == "$" and is_ident_start(c.peek(1)):
            c.advance()
            while is_ident_part(c.peek()):
                c.advance()
            continue
        if triple and c.starts('"""'):
            c.advance(3)
            break
        if not triple and c.peek() == '"':
            c.advance()
            break
        if not triple and c.peek() == "\n":
            break
        c.advance()


def skip_kotlin_char(c: Cursor) -> None:
    c.advance()
    if c.peek() == "\\":
        c.advance()
        if c.peek() == "u":
            c.advance(5)
        else:
            c.advance()
    elif c.peek() and c.peek() != "'":
        c.advance()
    if c.peek() == "'":
        c.advance()


def scan_kotlin(rel: str, text: str) -> list[tuple[str, int, str]]:
    findings: list[tuple[str, int, str]] = []
    scan_kotlin_code(Cursor(text), findings, rel, until_brace=False)
    return findings


def skip_quoted(c: Cursor, quote: str) -> None:
    c.advance()
    while c.i < c.n:
        if c.starts("\\"):
            c.advance(2)
            continue
        if c.peek() == "\n":
            return
        if c.peek() == quote:
            c.advance()
            return
        c.advance()


def skip_regex(c: Cursor) -> None:
    c.advance()
    in_class = False
    while c.i < c.n:
        if c.starts("\\"):
            c.advance(2)
            continue
        ch = c.peek()
        if ch == "\n" or ch == "":
            return
        if ch == "[" and not in_class:
            in_class = True
        elif ch == "]" and in_class:
            in_class = False
        elif ch == "/" and not in_class:
            c.advance()
            while c.peek().isalpha():
                c.advance()
            return
        c.advance()


def try_js_ident(c: Cursor) -> str | None:
    ch = c.peek()
    if not (ch == "_" or ch == "$" or ch.isalpha()):
        return None
    begin = c.i
    c.advance()
    while True:
        ch = c.peek()
        if ch == "_" or ch == "$" or ch.isalnum():
            c.advance()
            continue
        break
    return c.text[begin : c.i]


def skip_number(c: Cursor) -> None:
    if c.peek() == "0" and c.holds("xXoObB", offset=1):
        c.advance(2)
    while c.holds("0123456789abcdefABCDEF_."):
        c.advance()


def scan_js_code(c: Cursor, findings: list, rel: str, in_subst: bool) -> None:
    expr_start = True
    braces = 0
    while c.i < c.n:
        ch = c.peek()
        if c.holds(" \t\r\n"):
            c.advance()
            continue
        if c.starts("//"):
            findings.extend(take_until_eol(c, rel, 2))
            continue
        if c.starts("/*"):
            findings.extend(take_block(c, rel))
            continue
        if c.holds("'\""):
            skip_quoted(c, ch)
            expr_start = False
            continue
        if ch == "`":
            skip_template(c, findings, rel)
            expr_start = False
            continue
        if ch == "/" and expr_start:
            skip_regex(c)
            expr_start = False
            continue
        ident = try_js_ident(c)
        if ident is not None:
            expr_start = ident in JS_REGEX_KEYWORDS
            continue
        if ch.isdigit():
            skip_number(c)
            expr_start = False
            continue
        if ch == "{":
            braces += 1
            c.advance()
            expr_start = True
            continue
        if ch == "}":
            if in_subst and braces == 0:
                c.advance()
                return
            if braces:
                braces -= 1
            c.advance()
            expr_start = True
            continue
        if c.holds("([,;?:!~^%*+-<>&|="):
            c.advance()
            expr_start = True
            continue
        if c.holds(")]"):
            c.advance()
            expr_start = False
            continue
        if ch == ".":
            c.advance()
            expr_start = False
            continue
        c.advance()
        expr_start = False


def skip_template(c: Cursor, findings: list, rel: str) -> None:
    c.advance()
    while c.i < c.n:
        if c.starts("\\"):
            c.advance(2)
            continue
        if c.starts("${"):
            c.advance(2)
            scan_js_code(c, findings, rel, in_subst=True)
            continue
        if c.peek() == "`":
            c.advance()
            return
        c.advance()


def scan_js(rel: str, text: str) -> list[tuple[str, int, str]]:
    findings: list[tuple[str, int, str]] = []
    scan_js_code(Cursor(text), findings, rel, in_subst=False)
    return findings


def skip_single(c: Cursor) -> None:
    c.advance()
    while c.i < c.n and c.peek() != "'":
        c.advance()
    if c.peek() == "'":
        c.advance()


def skip_param(c: Cursor) -> None:
    c.advance(2)
    depth = 1
    while c.i < c.n and depth:
        ch = c.peek()
        if c.holds("'\""):
            quote = ch
            c.advance()
            while c.i < c.n and c.peek() != quote:
                if quote == '"' and c.starts("\\"):
                    c.advance(2)
                    continue
                c.advance()
            if c.peek() == quote:
                c.advance()
            continue
        if c.starts("${"):
            depth += 1
            c.advance(2)
            continue
        if ch == "}":
            depth -= 1
        c.advance()


def skip_shell_word(c: Cursor) -> None:
    while c.holds(" \t"):
        c.advance()
    if c.peek() == "'":
        skip_single(c)
        return
    if c.peek() == '"':
        scan_double(c, [], "")
        return
    while c.rejects(" \t\r\n|&;<>()"):
        if c.peek() == "\\":
            c.advance(2)
            continue
        c.advance()


def parse_heredoc(c: Cursor) -> tuple[str, bool] | None:
    c.advance(2)
    strip_tabs = False
    if c.peek() == "-":
        strip_tabs = True
        c.advance()
    while c.holds(" \t"):
        c.advance()
    if c.holds("'\""):
        quote = c.peek()
        c.advance()
        begin = c.i
        while c.i < c.n and c.peek() not in (quote, "\n"):
            c.advance()
        delim = c.text[begin : c.i]
        if c.peek() == quote:
            c.advance()
    else:
        begin = c.i
        while c.rejects(" \t\r\n|&;<>()"):
            if c.peek() == "\\":
                c.advance()
            c.advance()
        delim = c.text[begin : c.i].replace("\\", "")
    if delim == "":
        return None
    return delim, strip_tabs


def skip_heredoc_body(c: Cursor, delim: str, strip_tabs: bool) -> None:
    while c.i < c.n:
        begin = c.i
        while c.i < c.n and c.peek() != "\n":
            c.advance()
        line = c.text[begin : c.i]
        if strip_tabs:
            line = line.lstrip("\t")
        if c.peek() == "\n":
            c.advance()
        if line == delim:
            return


def scan_double(c: Cursor, findings: list, rel: str) -> None:
    c.advance()
    while c.i < c.n:
        if c.starts("\\"):
            c.advance(2)
            continue
        if c.starts("$("):
            c.advance(2)
            scan_shell_code(c, findings, rel, terminator=")")
            continue
        if c.starts("${"):
            skip_param(c)
            continue
        if c.peek() == "`":
            c.advance()
            scan_shell_code(c, findings, rel, terminator="`")
            continue
        if c.peek() == '"':
            c.advance()
            return
        c.advance()


def scan_shell_code(c: Cursor, findings: list, rel: str, terminator: str | None) -> None:
    parens = 0
    heredocs: list[tuple[str, bool]] = []
    while c.i < c.n:
        ch = c.peek()
        if ch == "\\" and terminator != "`":
            c.advance(2)
            continue
        if ch == "'":
            skip_single(c)
            continue
        if ch == '"':
            scan_double(c, findings, rel)
            continue
        if c.starts("$'"):
            c.advance(2)
            while c.i < c.n and c.peek() != "'":
                if c.starts("\\"):
                    c.advance(2)
                    continue
                c.advance()
            if c.peek() == "'":
                c.advance()
            continue
        if c.starts("${"):
            skip_param(c)
            continue
        if c.starts("$("):
            c.advance(2)
            scan_shell_code(c, findings, rel, terminator=")")
            continue
        if ch == "`":
            if terminator == "`":
                c.advance()
                return
            c.advance()
            scan_shell_code(c, findings, rel, terminator="`")
            continue
        if ch == "#":
            if c.i > 0 and c.text[c.i - 1] == "$":
                c.advance()
                continue
            findings.extend(take_until_eol(c, rel, 1))
            continue
        if c.starts("<<<"):
            c.advance(3)
            skip_shell_word(c)
            continue
        if c.starts("<<"):
            heredoc = parse_heredoc(c)
            if heredoc is not None:
                heredocs.append(heredoc)
            continue
        if ch == "(":
            parens += 1
            c.advance()
            continue
        if ch == ")":
            if terminator == ")" and parens == 0:
                c.advance()
                return
            if parens:
                parens -= 1
            c.advance()
            continue
        if ch == "\n" and heredocs:
            c.advance()
            for delim, strip_tabs in heredocs:
                skip_heredoc_body(c, delim, strip_tabs)
            heredocs = []
            continue
        c.advance()
    for delim, strip_tabs in heredocs:
        skip_heredoc_body(c, delim, strip_tabs)


def scan_shell(rel: str, text: str) -> list[tuple[str, int, str]]:
    findings: list[tuple[str, int, str]] = []
    scan_shell_code(Cursor(text), findings, rel, terminator=None)
    return findings


def skip_sql_quote(c: Cursor, quote: str) -> None:
    c.advance()
    while c.i < c.n:
        if c.peek() == quote:
            c.advance()
            if c.peek() == quote:
                c.advance()
                continue
            return
        c.advance()


def skip_dollar_quote(c: Cursor) -> bool:
    match = re.match(r"\$[A-Za-z_][A-Za-z0-9_]*\$|\$\$", c.text[c.i :])
    if match is None:
        return False
    tag = match.group(0)
    c.advance(len(tag))
    end = c.text.find(tag, c.i)
    if end == -1:
        while c.i < c.n:
            c.advance()
        return True
    while c.i < end:
        c.advance()
    c.advance(len(tag))
    return True


def scan_sql(rel: str, text: str) -> list[tuple[str, int, str]]:
    c = Cursor(text)
    findings: list[tuple[str, int, str]] = []
    while c.i < c.n:
        ch = c.peek()
        if c.holds("'\""):
            skip_sql_quote(c, ch)
            continue
        if ch == "$" and skip_dollar_quote(c):
            continue
        if c.starts("--"):
            findings.extend(take_until_eol(c, rel, 2))
            continue
        if c.starts("/*"):
            findings.extend(take_block(c, rel))
            continue
        c.advance()
    return findings


def scan_text(rel: str, suffix: str, text: str) -> list[tuple[str, int, str]]:
    if suffix in JS_EXTS:
        return scan_js(rel, text)
    if suffix == ".kts" or suffix == ".kt":
        return scan_kotlin(rel, text)
    if suffix == ".sh":
        return scan_shell(rel, text)
    if suffix == ".sql":
        return scan_sql(rel, text)
    return []


def iter_files(root: Path):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(name for name in dirnames if name not in SKIP_DIRS)
        for name in sorted(filenames):
            if name.endswith(".generated.ts"):
                continue
            yield Path(dirpath) / name


def scan_root(root: Path) -> list[tuple[str, int, str]]:
    findings: list[tuple[str, int, str]] = []
    for path in iter_files(root):
        if not path.is_file():
            continue
        rel = path.relative_to(root).as_posix()
        suffix = path.suffix
        if suffix not in JS_EXTS | {".kts", ".kt", ".sh", ".sql"}:
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        findings.extend(scan_text(rel, suffix, text))
    return findings


def main(argv: list[str]) -> int:
    if len(argv) != 1:
        print("usage: comment-ticket-guard.py <repo-root>", file=sys.stderr)
        return 2
    root = Path(argv[0])
    if not root.is_dir():
        print(f"::error::{argv[0]} is not a directory", file=sys.stderr)
        return 2
    findings = scan_root(root.resolve())
    if not findings:
        print("no ticket id in a comment")
        return 0
    for rel, line, message in findings:
        print(f"::error::{rel}:{line}: {message}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
