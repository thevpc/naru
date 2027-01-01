# Web client markdown rendering and text-file attachments — done

Completed on 2027-01-01.

- Built-in web client now renders agent markdown safely:
  - escapes HTML before formatting;
  - supports fenced code blocks, inline code, bold/italic, headings and bullet lists;
  - streaming chunks re-render progressively, and history replay uses the same renderer.
- Added text-file attachments alongside image attachments:
  - up to 8 files, 128 KiB per file, 256 KiB total;
  - binary files (NUL byte) are rejected with a clear message;
  - files are inserted into the sent turn as labelled fenced blocks and cleared after send;
  - chips with remove buttons show attached filenames.
- `NaruAdaptersTest` checks the page exposes `textFiles` and `renderMarkdown`; embedded
  JavaScript was extracted from the actual compiled `NaruWebAdapter.page()` and checked
  with `node --check` plus a direct `renderMarkdown` sample.
