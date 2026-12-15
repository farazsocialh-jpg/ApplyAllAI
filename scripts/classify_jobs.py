#!/usr/bin/env python3
"""Classify job records into ESCO-aligned category slugs."""

import argparse
import json
import re
from pathlib import Path

try:
    from sklearn.feature_extraction.text import TfidfVectorizer
    from sklearn.metrics.pairwise import cosine_similarity
    HAS_SKLEARN = True
except ImportError:
    TfidfVectorizer = None  # type: ignore[assignment]
    cosine_similarity = None  # type: ignore[assignment]
    HAS_SKLEARN = False

ROOT = Path(__file__).resolve().parents[1]

CATEGORIES = [
    "it_software",
    "data_ai",
    "healthcare",
    "finance",
    "design",
    "sales_marketing",
    "trades_manual",
    "operations_ngo",
    "environmental_science",
    "chemistry_materials",
    "academic_teaching",
    "research_postdoc",
    "laboratory_analytical",
    "water_wastewater",
    "clean_energy",
    "sustainability",
    "environmental_engineering",
    "general",
]

ANCHORS = {
    "it_software": "software engineer developer programmer backend frontend devops cloud infrastructure systems administrator network engineer cybersecurity",
    "data_ai": "data scientist machine learning ai artificial intelligence data analyst data engineer analytics bi business intelligence",
    "healthcare": "nurse doctor physician medical clinical healthcare hospital pharmacist therapist care worker",
    "finance": "accountant financial analyst banker auditor tax payroll budget controller investment",
    "design": "designer ux ui graphic product designer creative art director illustrator",
    "sales_marketing": "sales marketing growth account executive business development seo content social media brand",
    "trades_manual": "electrician plumber carpenter mechanic welder construction laborer technician maintenance",
    "operations_ngo": "operations manager project coordinator logistics supply chain humanitarian ngo program officer monitoring evaluation",
    "general": "assistant coordinator administrator specialist generalist intern entry level",
    "environmental_science": "environmental science environmental chemistry sustainability remediation pollution ecology earth science climate wastewater",
    "chemistry_materials": "chemistry analytical chemistry materials science nanomaterials spectroscopy ftir xrd sem gcms hplc aas",
    "academic_teaching": "lecturer senior lecturer assistant professor associate professor professor faculty teaching academic",
    "research_postdoc": "research fellow research associate postdoctoral researcher research scientist PhD doctorate",
    "laboratory_analytical": "laboratory scientist laboratory manager analytical chemist technician testing quality control",
    "water_wastewater": "water wastewater treatment water research hydrology aquatic",
    "clean_energy": "clean energy fuel cells renewable energy electrochemistry energy storage",
    "sustainability": "sustainability circular economy green chemistry environmental policy",
    "environmental_engineering": "environmental engineering remediation treatment plant waste management",
}

RULES = [
    (r"\b(software|developer|programmer|devops|backend|frontend|fullstack|full.stack|sre|cloud|infrastructure|systems? admin|network|cyber|security engineer|qa|mobile|ios|android|flutter|kotlin|entwickler|fachinformatiker|informatik|systemadministrator|développeur|ingénieur logiciel|ontwikkelaar|desarrollador|programador|programista|utvecklare)\b", "it_software"),
    (r"\b(data scientist|machine learning|ml engineer|ai engineer|artificial intelligence|data analyst|data engineer|analytics|business intelligence|bi analyst|sql|etl|datenanalyst|datenwissenschaftler|künstliche intelligenz|analyste de données|analista de datos|ciencia de dados)\b", "data_ai"),
    (r"\b(nurse|doctor|physician|medical|clinical|healthcare|hospital|pharmacist|therapist|care worker|paramedic|pflege|krankenpfleger|pflegekraft|arzt|ärztin|apotheker|klinik|gesundheit|infirmier|infirmière|médecin|santé|verpleegkundige|zorg|enfermero|médico|saúde|pielęgniarka|sjuksköterska)\b", "healthcare"),
    (r"\b(accountant|financial|finance|banker|auditor|tax|payroll|budget|controller|investment|treasury|buchhalter|buchhaltung|finanzen|steuerberater|wirtschaftsprüfer|comptable|contrôleur|contable|finanzas|financeiro|księgowy|ekonom)\b", "finance"),
    (r"\b(designer|ux|ui|graphic|creative|art director|illustrator|product design|grafik|gestalter|diseñador|graphiste|ontwerper)\b", "design"),
    (r"\b(sales|marketing|growth|account executive|business development|seo|content|social media|brand|copywriter|customer success|retail|cashier|barista|vertrieb|verkauf|außendienst|kundenberater|einzelhandel|commercial|vente|verkoop|ventas|vendas|sprzedaż|sälj)\b", "sales_marketing"),
    (r"\b(electrician|plumber|carpenter|mechanic|welder|construction|laborer|technician|maintenance|trades|warehouse|driver|forklift|elektriker|mechaniker|mechatroniker|schlosser|handwerker|monteur|bau|lager|fahrer|électricien|mécanicien|technicien|bâtiment|magasinier|magazijn|bouwvakker|electricista|mecánico|técnico|operario)\b", "trades_manual"),
    (r"\b(operations|project coordinator|project manager|logistics|supply chain|humanitarian|ngo|nonprofit|program officer|hr\b|human resources|recruiter|talent|legal|lawyer|counsel|teacher|tutor|logistik|spedition|projektmanager|betriebsleiter|personal|einkauf|logistique|chaîne d'approvisionnement|ressources humaines|juriste|logística|operaciones|recursos humanos)\b", "operations_ngo"),
    (r"\b(lecturer|senior lecturer|assistant professor|associate professor|professor|faculty|academic)\b", "academic_teaching"),
    (r"\b(research fellow|research associate|postdoctoral|postdoc|research scientist|researcher)\b", "research_postdoc"),
    (r"\b(environmental chemist|environmental scientist|environmental engineer|environmental)\b", "environmental_science"),
    (r"\b(analytical chemist|chemist|materials scientist|nanomaterial)\b", "chemistry_materials"),
    (r"\b(laboratory scientist|lab scientist|laboratory manager|lab manager|analytical)\b", "laboratory_analytical"),
    (r"\b(water research|wastewater|water scientist|hydrolog)\b", "water_wastewater"),
    (r"\b(clean energy|fuel cell|renewable energy)\b", "clean_energy"),
    (r"\b(sustainability researcher|sustainability)\b", "sustainability"),
    (r"\b(remediation)\b", "environmental_engineering"),
]

SKILL_VOCAB = (
    "python", "sql", "java", "kotlin", "javascript", "typescript", "react", "node",
    "aws", "azure", "gcp", "docker", "kubernetes", "terraform", "linux", "git",
    "power bi", "tableau", "excel", "spark", "airflow", "dbt", "snowflake",
    "machine learning", "pytorch", "tensorflow", "fastapi", "django", "spring",
    "figma", "salesforce", "sap", "autocad", "accounting", "nursing", "logistics",
    "ftir", "xrd", "sem", "gc-ms", "hplc", "aas", "spss", "arcgis", "osemosys",
    "origin", "chemdraw", "nanomaterials", "fuel cells", "wastewater",
)


def extract_skills_tags(title: str, description: str) -> str:
    hay = f"{title} {(description or '')[:1500]}".lower()
    hits = [s for s in SKILL_VOCAB if re.search(rf"\b{re.escape(s)}\b", hay)]
    return ",".join(hits[:10])


def stage1(title):
    t = (title or "").lower()
    for pat, cat in RULES:
        if re.search(pat, t):
            return cat
    return None


# Precompute anchors
_vectorizer = None
_anchor_matrix = None
if HAS_SKLEARN:
    _vectorizer = TfidfVectorizer(stop_words="english")
    _anchor_matrix = _vectorizer.fit_transform([ANCHORS[c] for c in CATEGORIES])


def stage2(title, description=""):
    text = f"{title} {description}".strip()
    if not text or not HAS_SKLEARN or _vectorizer is None or _anchor_matrix is None:
        return "general"
    try:
        vec = _vectorizer.transform([text])
        sims = cosine_similarity(vec, _anchor_matrix)[0]
        idx = int(sims.argmax())
        if sims[idx] < 0.05:
            return "general"
        return CATEGORIES[idx]
    except Exception:
        return "general"


def classify_record(rec):
    title = rec.get("title", "")
    desc = rec.get("description_text", "")
    cat = stage1(title)
    if cat is None:
        cat = stage2(title, desc)
    rec["category"] = cat
    rec["skills_tags"] = extract_skills_tags(title, desc)
    return rec


def classify_records(records):
    return [classify_record(dict(r)) for r in records]


def read_records(path):
    path = Path(path)
    records = []
    if path.suffix.lower() == ".jsonl":
        with path.open(encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    records.append(json.loads(line))
    elif path.suffix.lower() == ".json":
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            data = data.get("jobs", data.get("records", []))
        records = data
    elif path.suffix.lower() == ".csv":
        import csv
        with path.open(newline="", encoding="utf-8") as f:
            records = [r for r in csv.DictReader(f)]
    elif path.suffix.lower() == ".parquet":
        import duckdb
        con = duckdb.connect()
        rows = con.execute("SELECT * FROM read_parquet(?)", [str(path)]).fetchall()
        cols = [d[0] for d in con.description]
        records = [dict(zip(cols, r)) for r in rows]
    return records


def write_records(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.suffix.lower() == ".jsonl":
        with path.open("w", encoding="utf-8") as f:
            for r in records:
                f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")
    else:
        path.write_text(json.dumps(records, default=str, ensure_ascii=False), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True)
    parser.add_argument("--output", default=None)
    args = parser.parse_args()
    records = read_records(args.input)
    out_records = classify_records(records)
    if args.output:
        out_path = Path(args.output)
    else:
        inp = Path(args.input)
        out_path = inp.with_name(inp.stem + "_classified" + inp.suffix)
    write_records(out_records, out_path)
    print(f"Classified {len(out_records)} records -> {out_path}")


if __name__ == "__main__":
    main()
