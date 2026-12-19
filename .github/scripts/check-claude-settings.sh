#!/usr/bin/env bash
#
# No exemption syntax: an entry that should stand changes the rule here.
# Not caught: a value-taking option before a git or gh star (`git -C . *`),
# a star inside the verb (`gi* *`), and `rtk git *`.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"

if [ $# -gt 1 ]; then
    echo "usage: $(basename "$0") [settings.json]" >&2
    exit 2
fi

settings_file="${1-${script_dir}/../../.claude/settings.json}"

if [ ! -f "${settings_file}" ]; then
    echo "::error::${settings_file} does not exist, so nothing was checked"
    exit 1
fi

# Slurped, so `length == 1` refuses a stream of several JSON values.
readable='
    def entry_list: . == null or (type == "array" and all(.[]; type == "string"));
    length == 1
        and (.[0] | type == "object"
            and (.permissions | . == null or type == "object")
            and (.permissions.allow | entry_list)
            and (.permissions.deny | entry_list))
'

if ! jq -es "${readable}" "${settings_file}" > /dev/null; then
    echo "::error::${settings_file} is not one JSON object with lists of permission entries, so nothing was checked"
    exit 1
fi

rules='
    def parsed:
        split("(")[0] as $tool
        | {
            entry: .,
            tool: $tool,
            pattern: (if . == $tool then "*" else .[($tool | length) + 1:-1] end)
        }
        | if .tool == "Bash" then .pattern |= sub(":\\*\\z"; " *") else . end;

    # A final " *" matches the bare command too, but Claude Code says only when
    # it is the one wildcard in the pattern.
    def matches_bare_command: test("\\A[^*]* \\*\\z");

    def glob_regex:
        matches_bare_command as $matches_bare_command
        | if $matches_bare_command then .[:-2] else . end
        | gsub("(?<special>[\\\\^$.|?+(){}\\[\\]])"; "\\\(.special)")
        | gsub("\\*"; ".*")
        | "\\A" + . + (if $matches_bare_command then "( .*)?" else "" end) + "\\z";

    # Samples and not glob containment, which jq cannot compute. A deny that
    # matches only part of an allow is a carve-out, since deny wins.
    def named_commands: (if matches_bare_command then .[:-2] else gsub("\\*"; "") end), gsub("\\*"; "x");

    # Option words belong to the verb, since `git -C *` runs any git command;
    # the lookahead keeps a directory grant such as `scripts/*` whole.
    def wildcard_verb:
        sub("\\A(\\w+=\\S*\\s+)+"; "")
        | capture("\\A(?<verb>[^\\s*]*)(\\s+-\\S*)*[\\s*]*\\*\\z").verb
        | sub("\\A.*/(?=[^/])"; "");

    # A runner may take its program at any later word, so any star after it is any command.
    # git, gh, rtk and the directory changers take a subcommand or directory there, which wildcard_verb judges.
    def runner: [splits("\\s+") | select(test("\\A(\\w+=\\S*)?\\z") | not)][0] // "" | sub("\\A.*/(?=[^/])"; "");

    def names_a_file: test("/[\\w.*-]|\\w\\.[A-Za-z]");

    def has_line_range:
        test("\\d,(\\+?\\d+|\\$)p")
        or test("-L\\s*\\d+,\\+?\\d")
        or test("[A-Za-z]\\w*:L?\\d+-L?\\d")
        or test("#L\\d+-L?\\d")
        or test("NR\\s*[<>=]=?\\s*\\d.*NR\\s*[<>=]=?\\s*\\d");

    # The lookbehind is what tells a root from `HEAD~/x`, `src/home/x` and
    # `${DIR}/home/x`. `//Users` is how Claude Code spells an absolute path.
    def names_a_home: test("(?<![\\w.*~/)}\\]-])(/{1,3}(Users|home)/|~/)");

    def strings:
        if type == "object" then to_entries[] | .key, (.value | strings)
        elif type == "array" then .[] | strings
        elif type == "string" then .
        else empty end;

    def violation($rule): "::error::\(gsub("\n"; "%0A")): \($rule)";

    [.permissions.allow[]? | parsed] as $allowed
    | [.permissions.deny[]? | parsed] as $denied
    # Every program the destructive-git hook judges or runs through. The self-test checks this
    # copy against JUDGES and PREFIXES in the hook.
    | ("git gh cd pushd popd sh bash zsh dash ksh eval trap env command exec nohup time sudo xargs builtin noglob
        nocorrect nice timeout stdbuf setsid caffeinate doas script arch rtk" | [splits("\\s+")]) as $never_whole
    | (
        $allowed[]
        | select(.tool == "Bash" and (any(.pattern | wildcard_verb; IN("", $never_whole[]))
            or (.pattern | contains("*")
                and (runner | IN($never_whole[]) and (IN("git", "gh", "rtk", "cd", "pushd", "popd") | not)))))
        | .entry | violation("bare-verb wildcard on git, gh, cd, a shell or a program runner, so grant its subcommands instead")
    ), (
        $allowed[]
        | .tool as $tool
        | .pattern as $pattern
        | [
            $denied[]
            | select(.tool == $tool and ((.pattern | glob_regex) as $regex | all($pattern | named_commands; test($regex))))
            | .entry
        ] as $covering
        | select($covering != [])
        | .entry | violation("never applies, because deny covers all of it: \($covering | join(", "))")
    ), (
        $allowed[]
        | select(.pattern | names_a_file and has_line_range)
        | .entry | violation("pinned to a line range of one file, which belongs in settings.local.json")
    ), (
        strings
        | select(names_a_home)
        | violation("machine-specific path, which belongs in settings.local.json")
    )
'

if ! violations="$(jq -r "${rules}" "${settings_file}")"; then
    echo "::error::${settings_file} could not be checked"
    exit 1
fi

if [ -n "${violations}" ]; then
    printf '%s\n' "${violations}"
    exit 1
fi
