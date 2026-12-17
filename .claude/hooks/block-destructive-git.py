#!/usr/bin/env python3
"""It catches habits; GitHub branch protection is the guarantee. It expands no variable, opens no script file,
reads no text piped into a shell, and resolves no gh alias, `GIT_CONFIG_*`, exported `GIT_DIR`, or push refspec
or mirror set in a config file. Rulesets and REST writes to a file on a branch are not judged.

`shlex` cannot replace `Parser`: it reads a quoted ";" as an operator and knows no `$( )` or heredoc.
"""

from __future__ import annotations

import json
import os
import re
import shlex
import signal
import subprocess
import sys
from collections.abc import Iterator
from dataclasses import dataclass, field, replace
from fnmatch import fnmatchcase
from itertools import dropwhile

FORCE_PUSH = "force-push. Add new commits on top and push normally."
REMOTE_DELETE = "deleting a remote branch. GitHub deletes it when the PR merges; leave any other to a human."
PUSH_TO_MAIN = "push to main. Run `git push -u origin <branch>:<branch>` and open a PR."
REF_WRITE = (
    "writing a ref or branch protection through the API. "
    "Push with `git push -u origin <branch>:<branch>`; leave protection to a human."
)
UNCLEAR_PUSH = "push target unclear. Push with an explicit, literal refspec: `git push -u origin <branch>:<branch>`."
AMEND = "commit --amend. Make a new commit; the squash merge folds it in."
HARD_RESET = "reset --hard. Use `git reset --keep <commit>` or `git restore <path>`."
CLEAN = "git clean. List with `git clean -n`, then `rm` the files by name."
MERGE = "merging a PR. Stop at ready; a human merges."
UNCLEAR_OPTION = "a git option the shell would fill in. Spell the option out."
UNCLEAR_QUERY = (
    "a GraphQL body read from a pipe or file, which may merge a PR. "
    "Pass it with `-f query='...'` or a heredoc on `gh` itself."
)
UNREADABLE = (
    "git or gh in a command this hook cannot parse. "
    "Close its quotes, parentheses and heredocs, move any `case` out of parentheses, or split it."
)

# Below the timeout in settings.json, because Claude Code lets a command through when its hook times out.
TIME_LIMIT_SECONDS = 5


class Unparseable(ValueError):
    pass


@dataclass
class Command:
    words: list[str] = field(default_factory=list)
    stdin: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class Heredoc:
    command: Command
    delimiter: str
    strips_tabs: bool
    is_literal: bool


END = r"\Z"
CLOSE_PAREN = r"\)"
BLANK = r"(?:[ \t]|\\\n)+"
COMMENT = r"#[^\n]*"
WORD_END = r"(?=[ \t\n;&|()]|[<>](?!\()|\Z)"
REDIRECTION = r"\d*(<<<|<<-?|<>|[<>]&|&?>>?[|!]?|<)(?!\()"
ANSI_C_ESCAPE = r"\\(?:x([0-9a-fA-F]{1,2})|u([0-9a-fA-F]{1,4})|([0-7]{1,3})|(.))"

# Not `{ git push; }`, a group, nor `@{u}`, a revision.
BRACE_EXPANSION = r"\{[^\s{},]*,[^\s{}]*\}"

SUBSTITUTED = "$()"


class Parser:
    def __init__(self, text: str) -> None:
        self.text = text
        self.at = 0
        self.commands: list[Command] = []
        self.heredocs: list[Heredoc] = []

    def take(self, pattern: str) -> re.Match[str] | None:
        match = re.compile(pattern, re.DOTALL).match(self.text, self.at)
        if match:
            self.at = match.end()
        return match

    def script(self, end: str = END) -> None:
        command = self.next_command()
        while not self.take(end):
            redirection = self.take(REDIRECTION)
            if redirection:
                self.redirect(command, redirection[1])
            elif self.take(BLANK) or self.take(COMMENT) or self.arithmetic():
                continue
            elif self.take(r"\("):
                self.script(CLOSE_PAREN)
                command = self.next_command()
            elif self.take(r"\n"):
                self.read_heredocs()
                command = self.next_command()
            elif self.take(r"[;&|)]"):
                command = self.next_command()
            elif self.at == len(self.text):
                raise Unparseable
            else:
                word = self.word()
                # Its `x)` patterns would close the parentheses early and hide what follows.
                if end == CLOSE_PAREN and word == "case" and set(command.words) <= PREFIXES:
                    raise Unparseable
                command.words.append(word)
        if self.at == len(self.text) and self.heredocs:
            raise Unparseable

    def next_command(self) -> Command:
        self.commands.append(Command())
        return self.commands[-1]

    def redirect(self, command: Command, operator: str) -> None:
        self.take(BLANK)
        start = self.at
        target = self.word()
        if operator == "<<<":
            command.stdin.append(target)
        elif operator.startswith("<<"):
            is_literal = any(mark in self.text[start : self.at] for mark in "'\"\\")
            self.heredocs.append(Heredoc(command, target, operator == "<<-", is_literal))

    def read_heredocs(self) -> None:
        for heredoc in self.heredocs:
            body = self.heredoc_body(heredoc)
            heredoc.command.stdin.append(body if heredoc.is_literal else self.nested(body).pieces(END, quoted=True))
        self.heredocs.clear()

    def heredoc_body(self, heredoc: Heredoc) -> str:
        lines: list[str] = []
        while self.at < len(self.text):
            line = self.take(r"([^\n]*)\n?")[1]
            if heredoc.strips_tabs:
                line = line.lstrip("\t")
            if line == heredoc.delimiter:
                return "".join(lines)
            lines.append(line + "\n")
        raise Unparseable

    def nested(self, text: str) -> Parser:
        parser = Parser(text)
        parser.commands = self.commands
        return parser

    def word(self) -> str:
        return self.pieces(WORD_END, quoted=False)

    def pieces(self, end: str, quoted: bool) -> str:
        found: list[str] = []
        while not self.take(end):
            found.append(self.piece(quoted))
        return "".join(found)

    def piece(self, quoted: bool) -> str:
        if self.at == len(self.text):
            raise Unparseable
        if self.take(r"\\\n"):
            return ""
        escape = self.take(r"\\([\\$`\"])" if quoted else r"\\(.)")
        if escape:
            return escape[1]
        if self.take(r"\$"):
            return self.expansion(quoted)
        if self.take("`"):
            return self.backticks()
        if not quoted:
            if self.take("'"):
                return self.until_single_quote(r"([^']*)'")
            if self.take('"'):
                return self.pieces('"', quoted=True)
            if self.take(r"[<>]\("):
                return self.substitution()
            if self.take(BRACE_EXPANSION):
                return SUBSTITUTED
        return self.take(r"[\w./:=@,+%-]+|.")[0]

    def expansion(self, quoted: bool) -> str:
        if self.arithmetic():
            return SUBSTITUTED
        if self.take(r"\("):
            return self.substitution()
        if self.take(r"\{"):
            return self.braces(quoted)
        if not quoted and self.take("'"):
            return re.sub(ANSI_C_ESCAPE, ansi_c_character, self.until_single_quote(r"((?:[^'\\]|\\.)*)'"), flags=re.S)
        if not quoted and self.take('"'):
            return self.pieces('"', quoted=True)
        return "$"

    def arithmetic(self) -> bool:
        """Never rewinds to read `((a); b)` as subshells: a retry at each level is exponential in the nesting."""
        if not self.take(r"\(\("):
            return False
        depth = 2
        while depth > 1:
            if self.take(r"\("):
                depth += 1
            elif self.take(r"\)"):
                depth -= 1
            else:
                self.piece(quoted=True)
        if not self.take(r"\)"):
            raise Unparseable
        return True

    def substitution(self) -> str:
        self.script(CLOSE_PAREN)
        return SUBSTITUTED

    def braces(self, quoted: bool) -> str:
        while not self.take(r"\}"):
            if self.take('"'):
                self.pieces('"', quoted=True)
            else:
                self.piece(quoted)
        return SUBSTITUTED

    def backticks(self) -> str:
        body = self.take(r"((?:[^`\\]|\\.)*)`")
        if not body:
            raise Unparseable
        self.nested(re.sub(r"\\([\\$`])", r"\1", body[1])).script()
        return SUBSTITUTED

    def until_single_quote(self, pattern: str) -> str:
        body = self.take(pattern)
        if not body:
            raise Unparseable
        return body[1]


def ansi_c_character(escape: re.Match[str]) -> str:
    two_digits, four_digits, octal, other = escape.groups()
    if other:
        return {"n": "\n", "t": "\t", "r": "\r"}.get(other, other)
    return chr(int(octal, 8) if octal else int(two_digits or four_digits, 16))


@dataclass
class Checkout:
    cwd: str
    has_moved: bool = False
    new_branch: tuple[list[str], str] | None = None

    def move(self, new_branch: tuple[list[str], str] | None = None) -> None:
        self.has_moved = True
        self.new_branch = new_branch


@dataclass(frozen=True)
class Call:
    arguments: list[str]
    stdin: list[str]
    script: str
    checkout: Checkout


ASSIGNMENT = re.compile(r"[A-Za-z_]\w*(\[.*\])?\+?=")

# Any later word may be the program, so that `sudo -u git git push` needs no model of sudo's options.
PREFIXES = frozenset(
    "env command exec nohup time sudo xargs builtin noglob nocorrect nice timeout stdbuf setsid caffeinate doas "
    "script arch rtk function if then elif else while until do ! { coproc".split()
)
FIND_ACTIONS = frozenset({"-exec", "-execdir", "-ok", "-okdir"})
GIT_ENVIRONMENT = {"GIT_DIR": "--git-dir", "GIT_WORK_TREE": "--work-tree"}


def violations(script: str, checkout: Checkout) -> Iterator[str]:
    parser = Parser(script)
    parser.script()
    for command in parser.commands:
        for program, arguments in programs(command.words):
            yield from JUDGES[program](Call(arguments, command.stdin, script, checkout))


def programs(words: list[str]) -> Iterator[tuple[str, list[str]]]:
    is_prefixed = False
    for index, word in enumerate(words):
        is_first = index == 0 or words[index - 1] in FIND_ACTIONS
        program = os.path.basename(word)
        if is_first:
            is_prefixed = bool(ASSIGNMENT.match(word)) or program in PREFIXES
        if (is_first or is_prefixed) and program in JUDGES:
            options = git_environment(words[:index]) if program == "git" else []
            yield program, [*options, *words[index + 1 :]]


def git_environment(assignments: list[str]) -> list[str]:
    pairs = (assignment.partition("=") for assignment in assignments)
    return [f"{GIT_ENVIRONMENT[name]}={value}" for name, _, value in pairs if name in GIT_ENVIRONMENT]


def split_options(arguments: list[str], valued: frozenset[str]) -> tuple[dict[str, str], list[str]]:
    options: dict[str, str] = {}
    positionals: list[str] = []
    remaining = iter(arguments)
    for word in remaining:
        if word == "--":
            positionals.extend(remaining)
        elif word.startswith("--"):
            name, _, value = word.partition("=")
            options.pop(name, None)
            options[name] = next(remaining, "") if word in valued else value
        elif word.startswith("-") and word != "-":
            for index, letter in enumerate(word[1:], start=2):
                options.pop(f"-{letter}", None)
                options[f"-{letter}"] = ""
                if letter == "S":  # `git commit -S<key>`: the key is attached, so no letter after it is an option.
                    break
                if f"-{letter}" in valued:
                    attached = word[index:]
                    options[f"-{letter}"] = attached.lstrip("=") if attached else next(remaining, "")
                    break
        else:
            positionals.append(word)
    return options, positionals


SHELL_VALUED = frozenset({"-o", "-O", "--rcfile", "--init-file"})


def shell_violations(call: Call) -> Iterator[str]:
    options, positionals = split_options(call.arguments, SHELL_VALUED)
    # Every positional, because `bash +e -c` puts one before the script.
    for script in positionals if "-c" in options else call.stdin:
        yield from violations(script, call.checkout)


def directory_change(call: Call) -> Iterator[str]:
    call.checkout.move()
    yield from ()


def eval_violations(call: Call) -> Iterator[str]:
    yield from violations(" ".join(call.arguments), call.checkout)


HELP = frozenset({"-h", "--help"})
DRY_RUN = frozenset({"-n", "--dry-run"})
NO_DRY_RUN = "--no-dry-run"


@dataclass(frozen=True)
class Subcommand:
    """`valued` options take the next word, so `-m --amend` is a message."""

    valued: frozenset[str]
    banned: dict[str, str] = field(default_factory=dict)
    harmless: frozenset[str] = HELP


GIT_VALUED = frozenset(
    {"-C", "-c", "--git-dir", "--work-tree", "--namespace", "--super-prefix", "--config-env", "--attr-source"}
)

GIT_SUBCOMMANDS = {
    "push": Subcommand(
        valued=frozenset({"-o", "--push-option", "--receive-pack", "--exec", "--repo", "--recurse-submodules"}),
        banned={
            "-f": FORCE_PUSH,
            "--force": FORCE_PUSH,
            "--force-with-lease": FORCE_PUSH,
            "--force-if-includes": FORCE_PUSH,
            "--mirror": FORCE_PUSH,
            "-d": REMOTE_DELETE,
            "--delete": REMOTE_DELETE,
            "--prune": REMOTE_DELETE,
            "--all": PUSH_TO_MAIN,
            "--branches": PUSH_TO_MAIN,
        },
        harmless=HELP | DRY_RUN,
    ),
    "commit": Subcommand(
        valued=frozenset(
            "-m --message -F --file -C --reuse-message -c --reedit-message -t --template --author --date --fixup "
            "--squash --trailer --cleanup --pathspec-from-file -U --unified --inter-hunk-context".split()
        ),
        banned={"--amend": AMEND},
    ),
    "reset": Subcommand(
        valued=frozenset({"--pathspec-from-file", "-U", "--unified", "--inter-hunk-context"}),
        banned={"--hard": HARD_RESET},
    ),
    "clean": Subcommand(valued=frozenset({"-e", "--exclude"}), harmless=HELP | DRY_RUN),
}


def git_violations(call: Call) -> Iterator[str]:
    git_options, (name, *arguments) = split_git_options(call.arguments)
    if name in ("checkout", "switch"):
        is_new_branch = arguments[:-1] in (["-b"], ["-c"]) and is_static([*git_options, arguments[-1]])
        call.checkout.move(new_branch=(git_options, arguments[-1]) if is_new_branch else None)
        return
    subcommand = GIT_SUBCOMMANDS.get(name)
    if not subcommand:
        elsewhere = Checkout(call.checkout.cwd, has_moved=True)
        for script in nested_scripts(name, arguments):
            yield from violations(script, elsewhere)
        yield from alias_violations(call, git_options, name, arguments)
        return
    options, positionals = split_options(arguments, subcommand.valued)
    if subcommand.harmless & (options.keys() - DRY_RUN) or (subcommand.harmless & DRY_RUN and is_dry_run(options)):
        return
    for option in options:
        if "$" in option:
            yield UNCLEAR_OPTION
        # Git accepts any unique abbreviation of a long option.
        yield from (rule for banned, rule in subcommand.banned.items() if banned.startswith(option))
    if name == "clean":
        yield CLEAN
    if name == "push":
        if not is_static(positionals) or PUSH_CONFIG.search(" ".join(git_options)):
            yield UNCLEAR_PUSH
        for refspec in positionals[1:] or [""]:
            yield from refspec_violations(call, git_options, refspec)


def is_dry_run(options: dict[str, str]) -> bool:
    """Ordered by each option's last use, because git honors the last of `-n` and `--no-dry-run`."""
    toggles = [option in DRY_RUN for option in options if option in DRY_RUN or NO_DRY_RUN.startswith(option)]
    return toggles[-1:] == [True]


def is_static(words: list[str]) -> bool:
    return not any("$" in word or word.startswith("~") for word in words)


def split_git_options(arguments: list[str]) -> tuple[list[str], list[str]]:
    at = 0
    while at < len(arguments) and arguments[at].startswith("-"):
        at += 2 if arguments[at] in GIT_VALUED else 1
    return arguments[:at], arguments[at:] or [""]


PUSH_CONFIG = re.compile(r"remote\.\S*\.(push|mirror)\b|push\.default", re.IGNORECASE)

NESTED_AFTER = {"submodule": "foreach", "bisect": "run"}


def nested_scripts(name: str, arguments: list[str]) -> list[str]:
    if name == "rebase":
        # Every argument, not only the value of `--exec`: a branch name judged as a command line is harmless.
        return [re.sub(r"^(--e\w*=|-i?x)", "", argument) for argument in arguments]
    keyword = NESTED_AFTER.get(name)
    if keyword not in arguments:
        return []
    following = arguments[arguments.index(keyword) + 1 :]
    return [" ".join(dropwhile(lambda word: word.startswith("-"), following))]


def alias_violations(call: Call, git_options: list[str], name: str, arguments: list[str]) -> Iterator[str]:
    alias = (
        ask_git(call, git_options, "config", "--get", f"alias.{name}")
        or ask_git(call, git_options, "config", "--get", f"alias.{name}.command")
        or ""
    )
    if alias.startswith("!"):
        yield from violations(f"{alias[1:]} {shlex.join(arguments)}", call.checkout)
    elif alias:
        yield from git_violations(replace(call, arguments=[*git_options, *shlex.split(alias), *arguments]))


def refspec_violations(call: Call, git_options: list[str], refspec: str) -> Iterator[str]:
    if refspec.startswith("+"):
        yield FORCE_PUSH
    elif refspec.startswith(":"):
        yield REMOTE_DELETE
    else:
        yield from destination_violations(call, git_options, refspec)


def destination_violations(call: Call, git_options: list[str], refspec: str) -> Iterator[str]:
    source, colon, destination = refspec.partition(":")
    if colon:
        destinations = [destination]
    elif call.checkout.has_moved:
        options, branch = call.checkout.new_branch or (None, None)
        destinations = [branch] if options == git_options and source in ("HEAD", "@", branch) else []
    elif not is_static(git_options):
        destinations = []
    elif source in ("HEAD", "@"):
        destinations = [ask_git(call, git_options, "symbolic-ref", "HEAD")]
    else:
        # Under push.default=upstream, a branch cut from origin/main pushes to main even by its own name.
        branch = re.sub(r"^(refs/)?heads/", "", source)
        destinations = [source, ask_git(call, git_options, "rev-parse", "--symbolic-full-name", f"{branch}@{{push}}")]
    if not destinations:
        yield UNCLEAR_PUSH
    elif any(is_main(name) for name in destinations):
        yield PUSH_TO_MAIN


def is_main(destination: str | None) -> bool:
    if not destination:
        return False
    ref = re.sub(r"^refs/remotes/[^/]+/", "refs/heads/", destination)
    return any(fnmatchcase("refs/heads/main", f"{prefix}{ref}") for prefix in ("", "refs/", "refs/heads/"))


def ask_git(call: Call, git_options: list[str], *question: str) -> str | None:
    """A None lets the command through. Catch nothing broader: the time limit arrives as ValueError."""
    try:
        answer = subprocess.run(
            ["git", *git_options, *question],
            cwd=call.checkout.cwd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            encoding="utf-8",
            timeout=5,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    return answer.stdout.strip() if answer.returncode == 0 else None


GH_VALUED = frozenset(
    "-R --repo -X --method -f --raw-field -F --field --input -H --header -q --jq -t --template -p --preview --cache "
    "--hostname -b --body -c --comment".split()
)
GH_FIELDS = frozenset({"-f", "--raw-field", "-F", "--field", "--input"})
MERGE_ENDPOINT = re.compile(r"pulls/[^/]+/merge|/merges\b")
REF_ENDPOINT = re.compile(r"git/refs\b|branches/.+/(rename|protection)")
QUERY_FILE = re.compile(r"(?:^|\0)(?:-F|--field)[\0=]?query=@([^\0]*)")
MERGE_MUTATION = re.compile(r"mergePullRequest|enablePullRequestAutoMerge")
REF_MUTATION = re.compile(r"(create|update|delete)(BranchProtectionRule|Refs?)\b")


def gh_violations(call: Call) -> Iterator[str]:
    options, positionals = split_options(call.arguments, GH_VALUED)
    command = positionals[:2]
    if HELP & options.keys():
        return
    if command == ["pr", "merge"]:
        yield MERGE
    elif command == ["pr", "checkout"]:
        call.checkout.move()
    elif command == ["pr", "close"] and {"-d", "--delete-branch"} & options.keys():
        yield REMOTE_DELETE
    elif command[:1] == ["api"]:
        yield from api_violations(call, options, endpoint=command[-1])


def api_violations(call: Call, options: dict[str, str], endpoint: str) -> Iterator[str]:
    default_method = "POST" if GH_FIELDS & options.keys() else "GET"
    method = (options.get("-X") or options.get("--method") or default_method).upper()
    if method != "GET" and MERGE_ENDPOINT.search(endpoint):
        yield MERGE
    if method != "GET" and REF_ENDPOINT.search(endpoint):
        yield REMOTE_DELETE if method == "DELETE" and "git/refs" in endpoint else REF_WRITE
    if endpoint == "graphql":
        # The whole line, because the query may sit in a heredoc or in another command's output.
        if MERGE_MUTATION.search(call.script):
            yield MERGE
        if REF_MUTATION.search(call.script):
            yield REF_WRITE
        files = QUERY_FILE.findall("\0".join(call.arguments))
        if "--input" in options:
            files.append(options["--input"])
        if "-" in files and not call.stdin or any(file != "-" for file in files):
            yield UNCLEAR_QUERY


JUDGES = {
    "git": git_violations,
    SUBSTITUTED: git_violations,
    "gh": gh_violations,
    "eval": eval_violations,
    "trap": eval_violations,
    **dict.fromkeys(("cd", "pushd", "popd"), directory_change),
    **dict.fromkeys(("sh", "bash", "zsh", "dash", "ksh"), shell_violations),
}


def verdict(script: str, checkout: Checkout) -> str | None:
    try:
        return next(violations(script, checkout), None)
    except (ValueError, RecursionError):
        return UNREADABLE if re.search(r"\b(git|gh)\b", script) else None


def give_up(*_: object) -> None:
    raise Unparseable


def main() -> int:
    signal.signal(signal.SIGALRM, give_up)
    signal.alarm(TIME_LIMIT_SECONDS)
    call = json.load(sys.stdin.buffer)
    rule = verdict(call["tool_input"]["command"], Checkout(call["cwd"]))
    if not rule:
        return 0
    print(f"Blocked: {rule}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
