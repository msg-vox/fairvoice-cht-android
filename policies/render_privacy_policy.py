#!/usr/bin/env python3
"""Render the English, French, Hindi, and Nepali Fairvoice policies. Install dependencies with:

  python3 -m pip install -r policies/requirements.txt

Run without arguments to create policies/FAIRVOICE_PRIVACY_POLICY.html and
its .fr, .hi, and .ne translations, or pass --output PATH to choose the
English destination. Translations are written beside it with language suffixes.
"""

import argparse
from html import escape
from pathlib import Path
from urllib.parse import quote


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
    help="English HTML file; also creates sibling .fr, .hi, and .ne pages (default: beside the source policy)",
  )
  args = parser.parse_args()
  try:
    import markdown
  except ImportError:
    parser.exit(1, "Missing Markdown dependency. Install with: python3 -m pip install "
                f"-r {Path(__file__).resolve().with_name('requirements.txt')}\n")

  source = Path(__file__).resolve().with_name("FAIRVOICE_PRIVACY_POLICY.md")
  pages = (
    ("en", source, args.output, "Fairvoice Privacy Policy",
     "Fairvoice Privacy Policy: information use, privacy rights, and contact details.",
     "English", "Language"),
    ("fr", source.with_suffix(".fr.md"), args.output.with_stem(args.output.stem + ".fr"),
     "Politique de confidentialité de Fairvoice",
     "Politique de confidentialité de Fairvoice : utilisation des informations, droits et coordonnées.",
     "Français", "Langue"),
    ("hi", source.with_suffix(".hi.md"), args.output.with_stem(args.output.stem + ".hi"),
     "Fairvoice गोपनीयता नीति",
     "Fairvoice गोपनीयता नीति: जानकारी का उपयोग, गोपनीयता अधिकार और संपर्क विवरण।",
     "हिन्दी", "भाषा"),
    ("ne", source.with_suffix(".ne.md"), args.output.with_stem(args.output.stem + ".ne"),
     "Fairvoice गोपनीयता नीति",
     "Fairvoice गोपनीयता नीति: जानकारीको प्रयोग, गोपनीयता अधिकार र सम्पर्क विवरण।",
     "नेपाली", "भाषा"),
  )
  try:
    documents = []
    for language, policy_source, output, title, description, _, navigation_label in pages:
      content = markdown.markdown(policy_source.read_text(encoding="utf-8"), output_format="html")
      links = "\n      ".join(
        f'<a href="{escape(quote(alternate.name))}" hreflang="{alternate_language}" '
        f'lang="{alternate_language}">{escape(label)}</a>'
        for alternate_language, _, alternate, _, _, label, _ in pages
        if alternate_language != language
      )
      document = f"""<!doctype html>
<html lang="{language}">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="description" content="{escape(description)}">
  <title>{escape(title)}</title>
  <style>{STYLE}</style>
</head>
<body>
  <main>
    <nav aria-label="{escape(navigation_label)}">
      {links}
    </nav>
{content}
  </main>
</body>
</html>
"""
      documents.append((output, document))
    for output, document in documents:
      output.write_text(document, encoding="utf-8")
      print(f"Created {output}")
  except OSError as error:
    parser.exit(1, f"Could not render policy: {error}\n")


if __name__ == "__main__":
  main()
