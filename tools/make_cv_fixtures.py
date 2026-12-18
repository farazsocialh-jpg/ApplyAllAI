#!/usr/bin/env python3
"""Build the anonymised CV test corpus in app/src/test/resources/cv/.

The documents are synthetic: the people, employers and contact details are
invented. They exist to exercise layouts the parser must read (two-column PDF,
two-page DOCX with a table and a page break, German plain text, image-only
scan). Re-run this script to regenerate the committed files.
"""

from pathlib import Path
import zipfile

from fpdf import FPDF
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parent.parent / "app/src/test/resources/cv"
OUT.mkdir(parents=True, exist_ok=True)


def write_docx(path: Path) -> None:
    document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body>
<w:p><w:r><w:rPr><w:b/><w:sz w:val="40"/></w:rPr><w:t>Alex Morgan</w:t></w:r></w:p>
<w:p><w:r><w:t>Senior Data Engineer</w:t></w:r></w:p>
<w:p><w:r><w:t>alex.morgan@example.com | +44 7700 900123 | London, United Kingdom</w:t></w:r></w:p>
<w:p><w:r><w:t>PROFESSIONAL SUMMARY</w:t></w:r></w:p>
<w:p><w:r><w:t>Data engineer with 8 years of experience building analytics platforms in Python and SQL.</w:t></w:r></w:p>
<w:tbl>
<w:tr><w:tc><w:p><w:r><w:t>Core Skills</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Python, SQL, Airflow, dbt</w:t></w:r></w:p></w:tc></w:tr>
<w:tr><w:tc><w:p><w:r><w:t>Cloud</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>AWS, Snowflake, Databricks</w:t></w:r></w:p></w:tc></w:tr>
</w:tbl>
<w:p><w:r><w:br w:type="page"/></w:r></w:p>
<w:p><w:r><w:t>PROFESSIONAL EXPERIENCE</w:t></w:r></w:p>
<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Senior Data Engineer</w:t></w:r></w:p>
<w:p><w:r><w:t>Northwind Analytics, London, United Kingdom | Jan 2021 - Present</w:t></w:r></w:p>
<w:p><w:r><w:t>Built Airflow pipelines in Python that process two billion rows a day.</w:t></w:r></w:p>
<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Data Engineer</w:t></w:r></w:p>
<w:p><w:r><w:t>Bluepeak Ltd, Manchester, United Kingdom | Mar 2018 - Dec 2020</w:t></w:r></w:p>
<w:p><w:r><w:t>Migrated legacy ETL jobs to dbt and Snowflake.</w:t></w:r></w:p>
<w:p><w:r><w:t>EDUCATION</w:t></w:r></w:p>
<w:p><w:r><w:t>University of Leeds | 2014 - 2018 | BSc Computer Science</w:t></w:r></w:p>
<w:sectPr/>
</w:body>
</w:document>
"""
    content_types = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>
"""
    rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>
"""
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("_rels/.rels", rels)
        archive.writestr("word/document.xml", document)


def write_two_column_pdf(path: Path) -> None:
    pdf = FPDF(format="A4")
    pdf.set_auto_page_break(False)
    pdf.set_margins(15, 15, 15)
    pdf.add_page()
    pdf.set_font("Helvetica", "B", 20)
    pdf.set_xy(15, 15)
    pdf.cell(0, 10, "Priya Nair", new_x="LMARGIN", new_y="NEXT")
    pdf.set_font("Helvetica", "", 11)
    pdf.cell(0, 6, "BI Analyst", new_x="LMARGIN", new_y="NEXT")
    pdf.cell(0, 6, "priya.nair@example.com | +971 50 123 4567 | Dubai, United Arab Emirates", new_x="LMARGIN", new_y="NEXT")

    # Left column.
    pdf.set_font("Helvetica", "B", 11)
    pdf.set_xy(15, 45)
    pdf.cell(80, 6, "TECHNICAL SKILLS", new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "", 10)
    for line in ("Power BI, Tableau", "SQL, Python", "Azure, Databricks", "Apache Airflow, dbt"):
        pdf.cell(80, 5, line, new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "B", 11)
    pdf.cell(80, 8, "EDUCATION", new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "", 10)
    for line in ("University of Leeds", "2014 - 2018", "BSc Computer Science"):
        pdf.cell(80, 5, line, new_x="LEFT", new_y="NEXT")

    # Right column.
    pdf.set_font("Helvetica", "B", 11)
    pdf.set_xy(110, 45)
    pdf.cell(85, 6, "PROFESSIONAL EXPERIENCE", new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "B", 10)
    pdf.cell(85, 5, "BI Analyst", new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "", 10)
    pdf.cell(85, 5, "Northwind Retail, Dubai", new_x="LEFT", new_y="NEXT")
    pdf.cell(85, 5, "Jan 2021 - Present", new_x="LEFT", new_y="NEXT")
    for line in ("Built Power BI dashboards", "for finance and operations", "across five markets.",):
        pdf.cell(85, 5, line, new_x="LEFT", new_y="NEXT")
    pdf.ln(2)
    pdf.set_font("Helvetica", "B", 10)
    pdf.cell(85, 5, "Reporting Analyst", new_x="LEFT", new_y="NEXT")
    pdf.set_font("Helvetica", "", 10)
    pdf.cell(85, 5, "Bluepeak Ltd, Dubai", new_x="LEFT", new_y="NEXT")
    pdf.cell(85, 5, "Mar 2018 - Dec 2020", new_x="LEFT", new_y="NEXT")
    for line in ("Wrote SQL models and Excel", "reports for customer success."):
        pdf.cell(85, 5, line, new_x="LEFT", new_y="NEXT")

    pdf.add_page()
    pdf.set_font("Helvetica", "B", 11)
    pdf.set_xy(15, 15)
    pdf.cell(0, 6, "CERTIFICATIONS", new_x="LMARGIN", new_y="NEXT")
    pdf.set_font("Helvetica", "", 10)
    pdf.cell(0, 5, "Microsoft Certified: Power BI Data Analyst Associate", new_x="LMARGIN", new_y="NEXT")
    pdf.cell(0, 5, "Google Cloud Professional Data Engineer", new_x="LMARGIN", new_y="NEXT")
    pdf.output(str(path))


def write_german_text(path: Path) -> None:
    path.write_text(
        """Lena Müller
Data Analystin
lena.mueller@example.de | +49 30 1234567 | Berlin, Deutschland

ZUSAMMENFASSUNG
Data Analystin mit sechs Jahren Erfahrung in SQL, Python und Power BI für Finanzteams.

BERUFSERFAHRUNG
Senior Data Analystin
Nordwind GmbH, Berlin | Jan 2021 - heute
Erstellte Power BI Dashboards für Finanz und Operations in fünf Märkten.
Baute SQL Modelle und Airflow Pipelines für das Reporting.

Data Analystin
Blaupunkt AG, Hamburg | Mar 2018 - Dec 2020
Automatisierte Monatsberichte mit Python und Excel.

AUSBILDUNG
Technische Universität Berlin | 2014 - 2018 | BSc Informatik

KENNTNISSE
SQL, Python, Power BI, Azure, Apache Airflow, dbt

ZERTIFIKATE
Microsoft Certified: Power BI Data Analyst Associate
""",
        encoding="utf-8",
    )


def write_single_column_text(path: Path) -> None:
    path.write_text(
        """Jordan Lee
Platform Engineer
jordan.lee@example.com | +1 415 555 0134 | Austin, United States

SUMMARY
Platform engineer with seven years of experience in Kubernetes, Terraform and AWS.

EXPERIENCE
Senior Platform Engineer
Northwind Cloud, Austin, United States | Feb 2020 - Present
Operated Kubernetes clusters for 200 services and cut deploy time by half.
Built Terraform modules for every production account.

Platform Engineer
Bluepeak Systems, Austin, United States | Jun 2017 - Jan 2020
Automated CI/CD pipelines and incident runbooks.

EDUCATION
University of Texas | 2013 - 2017 | BSc Software Engineering

SKILLS
Kubernetes, Terraform, AWS, Docker, Python, CI/CD
""",
        encoding="utf-8",
    )


def write_scanned_pdf(path: Path) -> None:
    image = Image.new("RGB", (1240, 1754), "white")
    draw = ImageDraw.Draw(image)
    lines = [
        "SAM TAYLOR",
        "DATA ENGINEER",
        "sam.taylor@example.com | +44 7700 900456 | Leeds, United Kingdom",
        "",
        "SUMMARY",
        "Data engineer with five years of experience in SQL and Python.",
        "",
        "EXPERIENCE",
        "Data Engineer",
        "Northwind Analytics, Leeds | 2020 - Present",
        "Built ETL pipelines in Python and SQL.",
        "",
        "EDUCATION",
        "University of Leeds | 2016 - 2020 | BSc Computer Science",
    ]
    y = 120
    for line in lines:
        draw.text((120, y), line, fill="black")
        y += 46
    image.save(path, "PDF", resolution=150.0)


write_docx(OUT / "two_page_table_english.docx")
write_two_column_pdf(OUT / "two_column_english.pdf")
write_german_text(OUT / "single_column_german.txt")
write_single_column_text(OUT / "single_column_english.txt")
write_scanned_pdf(OUT / "scanned_english.pdf")
print("wrote fixtures to", OUT)
