#!/usr/bin/env python3
"""Arma programas/guia.json: la programación de los canales de aire argentinos (y los
programas más conocidos en cualquier canal) para las próximas 30 horas. La app la usa
para "Destacados de la TV" cuando no hay partidos. Corre en GitHub Actions, así que no
gasta nada del servidor de JhaKet."""
import calendar, gzip, io, json, re, time, urllib.request
import xml.etree.ElementTree as ET

FUENTE = "https://www.open-epg.com/files/argentina.xml.gz"
CANALES = {  # id de la guía -> nombres con los que puede aparecer en las listas
    "Telefe.ar": ["telefe"],
    "ElTrece.ar": ["eltrece", "trece", "canal13"],
    "America.ar": ["america", "americatv", "americahd"],
    "ElNueve.ar": ["elnueve", "canal9", "nueve"],
    "TVPublica.ar": ["tvpublica", "television publica", "canal7"],
    "NetTV.ar": ["nettv", "net"],
}
TOP = re.compile(r"masterchef|gran hermano|ahora ca[ií]go|cort[aá] por lozano|8 escalones|bendita|pe[ñn]a de morfi|"
                 r"\bla voz\b|survivor|bienvenidos a bordo|millonario|cuesti[oó]n de peso|mirtha|intrusos|barbarie|"
                 r"hotel de los famosos|pol[eé]mica en el bar|pasapalabra|bake off|los profesionales", re.I)
NO = re.compile(r"sin t[ií]tulo|televenta|infomercial|teletienda|cierre de transmisi", re.I)

def fecha(v):
    m = re.match(r"(\d{14})\s*([+-]\d{4})?", v or "")
    if not m:
        return 0
    t = time.strptime(m.group(1), "%Y%m%d%H%M%S")
    seg = calendar.timegm(t)
    if m.group(2):
        z = m.group(2); off = (int(z[1:3]) * 60 + int(z[3:5])) * 60
        seg -= off if z[0] == "+" else -off
    return seg * 1000

def main():
    datos = urllib.request.urlopen(urllib.request.Request(FUENTE, headers={"User-Agent": "JhaKet-guia"}), timeout=120).read()
    xml = gzip.decompress(datos)
    ahora = int(time.time() * 1000); hasta = ahora + 30 * 3600 * 1000
    nombres, salida = {}, {}
    for _, el in ET.iterparse(io.BytesIO(xml), events=("end",)):
        if el.tag == "channel":
            nombres[el.get("id")] = [(d.text or "").replace(".ar", "").strip() for d in el.findall("display-name")]
            el.clear()
        elif el.tag == "programme":
            cid = el.get("channel") or ""
            titulo = (el.findtext("title") or "").strip()
            ini, fin = fecha(el.get("start")), fecha(el.get("stop"))
            el.clear()
            if not titulo or NO.search(titulo) or fin <= ahora or ini > hasta:
                continue
            if cid not in CANALES and not TOP.search(titulo):
                continue
            c = salida.setdefault(cid, {"progs": []})
            c["progs"].append([ini, fin, titulo])
    for cid, c in salida.items():
        c["nombres"] = sorted(set(CANALES.get(cid, []) + [n for n in nombres.get(cid, []) if n]))
        c["progs"].sort()
    with open("programas/guia.json", "w", encoding="utf-8") as f:
        json.dump({"generado": ahora, "canales": salida}, f, ensure_ascii=False, separators=(",", ":"))
    print("canales", len(salida), "programas", sum(len(c["progs"]) for c in salida.values()))

if __name__ == "__main__":
    main()
