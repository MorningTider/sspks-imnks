import { readFile, readdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { format } from "prettier";
import java from "prettier-plugin-java";

const check = process.argv.includes("--check");
const root = "../server/src";

function moveClosingParentheses(source) {
    const output = [];
    let insideTextBlock = false;
    let insideBlockComment = false;
    for (const line of source.split("\n")) {
        const previous = output.at(-1);
        if (
            !insideTextBlock &&
            !insideBlockComment &&
            /^\s*\)/.test(line) &&
            previous?.trim() &&
            !/\/\//.test(previous.replace(/"(?:\\.|[^"\\])*"/g, ""))
        ) {
            output[output.length - 1] = previous.trimEnd() + line.trimStart();
        } else {
            output.push(line);
        }

        if (!insideBlockComment && !line.trimStart().startsWith("//")) {
            const markers = line.match(/(?<!\\)"""/g);
            if (markers && markers.length % 2 !== 0) {
                insideTextBlock = !insideTextBlock;
            }
        }
        if (!insideTextBlock) {
            if (line.trimStart().startsWith("/*")) insideBlockComment = true;
            if (line.includes("*/")) insideBlockComment = false;
        }
    }
    return output.join("\n");
}

const entries = await readdir(root, { recursive: true, withFileTypes: true });
for (const entry of entries) {
    if (!entry.isFile() || !entry.name.endsWith(".java")) continue;

    const path = join(entry.parentPath ?? entry.path, entry.name);
    const original = await readFile(path, "utf8");
    const formatted = await format(original, {
        parser: "java",
        plugins: [java],
        tabWidth: 4,
    });
    const adjusted = moveClosingParentheses(formatted);
    if (original === adjusted) continue;
    if (check) {
        process.exitCode = 1;
        process.stderr.write(`${path} requires Java formatting\n`);
    } else {
        await writeFile(path, adjusted);
    }
}
