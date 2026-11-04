#!/usr/bin/env python3
"""Render the Fairvoice policy. Install dependencies with:

  python3 -m pip install -r policies/requirements.txt

Run without arguments to create policies/FAIRVOICE_PRIVACY_POLICY.html,
or pass --output PATH to choose another destination.
"""

import argparse
from html import escape
from pathlib import Path


STYLE = """
:root {
  color-scheme: light;
  font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  color: #243343;
  background: #f2f5f7;
  font-size: 100%;
  line-height: 1.7;
}
* { box-sizing: border-box; }
body { margin: 0; padding: 3rem 1.25rem; }
main {
  max-width: 52rem;
  margin: 0 auto;
  padding: clamp(1.25rem, 5vw, 3.5rem);
  background: #fff;
  border: 1px solid #dce3e8;
  border-radius: 1rem;
  overflow-wrap: anywhere;
}
h1, h2, h3 { color: #153b50; line-height: 1.25; }
h1 { font-size: clamp(1.9rem, 5vw, 2.7rem); margin: 0 0 1.25rem; }
h2 {
  font-size: 1.4rem;
  margin: 2.5rem 0 1rem;
  padding-top: 1.25rem;
  border-top: 1px solid #dce3e8;
}
p, ul, ol { margin: 1rem 0; }
ul, ol { padding-left: 1.5rem; }
li + li { margin-top: .65rem; }
a { color: #005c83; text-underline-offset: .18em; }
a:hover { text-decoration-thickness: .15em; }
a:focus-visible { outline: 3px solid #005c83; outline-offset: 4px; }
@media (max-width: 36rem) {
  body { padding: 0; }
  main { border: 0; border-radius: 0; }
}
@media print {
  body { padding: 0; background: #fff; }
  main { max-width: none; padding: 0; border: 0; }
  h2, h3 { break-after: avoid; }
  a { color: inherit; }
}
"""


def main():
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument(
    "--output", type=Path,
    default=Path(__file__).resolve().with_name("FAIRVOICE_PRIVACY_POLICY.html"),
    help="destination HTML file (default: beside the source policy)",
  )
  args = parser.parse_args()
  try:
    import markdown
  except ImportError:
    parser.exit(1, "Missing Markdown dependency. Install with: python3 -m pip install "
                f"-r {Path(__file__).resolve().with_name('requirements.txt')}\n")

  source = Path(__file__).resolve().with_name("FAIRVOICE_PRIVACY_POLICY.md")
  try:
    policy = source.read_text(encoding="utf-8")
    content = markdown.markdown(policy, output_format="html")
    title = escape("Fairvoice Privacy Policy")
    document = f"""<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="description" content="Fairvoice Privacy Policy: information use, privacy rights, and contact details.">
  <title>{title}</title>
  <style>{STYLE}</style>
</head>
<body>
  <main>
{content}
  </main>
</body>
</html>
"""
    args.output.write_text(document, encoding="utf-8")
  except OSError as error:
    parser.exit(1, f"Could not render policy: {error}\n")
  print(f"Created {args.output}")


if __name__ == "__main__":
  main()
