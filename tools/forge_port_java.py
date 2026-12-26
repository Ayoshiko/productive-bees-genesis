"""Shared Java token helpers for the offline Forge port checks."""
from __future__ import annotations

import re
from dataclasses import dataclass, field


# Keep literals intact so their comment markers and delimiters are inert.
_TOKEN = re.compile(
    r'//[^\n]*|/\*[\s\S]*?\*/|"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|'
    r"'(?:\\.|[^'\\\n])*'|[\w$]+|\S"
)
_PAIRS = {'(': ')', '[': ']', '{': '}'}


@dataclass(eq=False)
class Token:
    """A source occurrence, identified by object identity even on the same line."""

    text: str
    line: int
    body: list[Token] = field(default_factory=list)


def parse(source, file):
    """Group (), [] and {} under their opening token and track one-based lines."""
    root = Token('', 1)
    stack = [root]
    last, line = 0, 1
    for match in _TOKEN.finditer(source):
        line += source.count('\n', last, match.start())
        last = match.start()
        text = match.group()
        if text.startswith(('//', '/*')):
            continue
        if text in _PAIRS.values():
            if _PAIRS.get(stack[-1].text) != text:
                raise ValueError(f'{file}:{line}: unexpected {text}')
            stack.pop()
            continue
        token = Token(text, line)
        stack[-1].body.append(token)
        if text in _PAIRS:
            stack.append(token)
    if len(stack) != 1:
        raise ValueError(f'{file}:{stack[-1].line}: unclosed {stack[-1].text}')
    return root.body


def compact(tokens, separate_words=False):
    """Reassemble tokens with matching delimiters and optional word spacing."""
    parts = []
    for token in tokens:
        if separate_words and parts and parts[-1][-1].isalnum() and token.text[0].isalnum():
            parts.append(' ')
        parts.append(token.text)
        if token.text in _PAIRS:
            parts.extend((compact(token.body, separate_words), _PAIRS[token.text]))
    return ''.join(parts)


def split(tokens, delimiter=','):
    """Split at this nesting level, ignoring a trailing delimiter."""
    parts = []
    start = 0
    for i, token in enumerate(tokens):
        if token.text == delimiter:
            parts.append(tokens[start:i])
            start = i + 1
    if start < len(tokens):
        parts.append(tokens[start:])
    return parts
