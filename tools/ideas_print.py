"""Reads the app's assistant preferences (XML) from stdin and prints the saved ideas. Never prints the helper key."""
import datetime, html, json, re, sys

xml = sys.stdin.read()
m = re.search(r'<string name="ideas">(.*?)</string>', xml, re.S)
ideas = json.loads(html.unescape(m.group(1))) if m else []
if not ideas:
    print("No ideas saved yet.")
for n, i in enumerate(ideas, 1):
    when = datetime.datetime.fromtimestamp(i.get("at", 0) / 1000).strftime("%d %b %H:%M")
    flag = "" if i.get("possible", True) is not False else "  [not possible here: %s]" % i.get("why", "")
    print(f"{n}. {when}  {i['text']}{flag}")
