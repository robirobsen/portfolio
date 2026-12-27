# Portfolio Performance mit Buchungs-API und Optionsprämien

Dieser experimentelle Fork erweitert die Desktop-App von [Portfolio Performance](https://github.com/portfolio-performance/portfolio). Der Zweig [integration/desktop](https://github.com/robirobsen/portfolio/tree/integration/desktop) enthält die hier beschriebenen Änderungen. [master](https://github.com/robirobsen/portfolio/tree/master) bleibt der Vergleichsstand des Originals.

**Bitte nur mit einer separaten Dateikopie testen.** Sobald diese Version Optionsprämien speichert, verwendet sie das experimentelle Dateiformat 71. Ältere Programme können die Datei dann nicht mehr öffnen. Die offiziellen Downloads und Updates enthalten die Änderungen dieses Forks nicht. Es gibt hier derzeit Quellcode, kein eigenes Installationspaket.

## Was ist neu?

| Funktion | So verwendest du sie | Stand |
| --- | --- | --- |
| Buchungen über REST und MCP | Buchungen lesen, anlegen, ersetzen oder löschen. Einen Stapel erst prüfen und anschließend mit der ID der Vorschau übernehmen. | [Vorschlag #6562](https://github.com/portfolio-performance/portfolio/pull/6562) |
| Optionsprämien | Erhaltene und gezahlte Prämien getrennt von Zinsen und Gebühren erfassen und im Zahlungsbericht auswerten. | [Vorschlag #6563](https://github.com/portfolio-performance/portfolio/pull/6563) |
| Frühere Zinsbuchungen umstellen | Mit `pp_reclassify_option_premiums` bis zu 200 einzeln belegte Einträge prüfen und gemeinsam umstellen. Buchungskennung, Notiz, Konto, Datum und Betrag bleiben erhalten. | Nur im Fork |
| Offene Optionen | Unter **Berichte → Performance → Derivate** die gemeldeten Short Calls und Short Puts für alle Depots oder ein einzelnes Depot ansehen. | Nur im Fork |

Die beiden Vorschläge können unabhängig voneinander geprüft werden. Der Titel und der Dialog **Über Portfolio Performance** kennzeichnen die Testversion. Für den lokalen Server gibt es eine [Anleitung mit Beispielen](name.abuchen.portfolio.rest/README.md), den [REST-Vertrag](name.abuchen.portfolio.rest/openapi.yaml) und die [MCP-Werkzeuge](name.abuchen.portfolio.rest/mcp-tools.json).

**Zugriff und Buchungskontrolle.** Ein freigeschalteter Client kann in der freigegebenen Datei auch schreiben. Nur vertrauenswürdige Clients mit Testdateien koppeln. Die Umstellung prüft die angegebene Belegreferenz auf Vorhandensein. Den fachlichen Belegabgleich musst du vorab durchführen. Echte Zinsen und gesonderte Gebühren bleiben außerhalb der Auswahl. Änderungen werden in der Desktop-App gespeichert.

## Derivatebestand importieren

Die Ansicht zeigt den zuletzt importierten Stichtag. Sie bezieht keine Livekurse und verändert weder den Depotwert noch den Kontostand. Aus einer Prämie allein lässt sich kein offener Kontrakt ableiten. Im Fenster **Derivate** kannst du eine JSON-Datei prüfen und anschließend den gesamten Bestand aller Depots ersetzen. Ein älterer Stand wird abgelehnt. Ein ausdrücklich bestätigtes leeres Array entfernt alle Positionen aus der Ansicht.

Beispiel mit fiktiven Daten. Ersetze die Depotkennung durch die UUID aus `pp_list_investment_accounts`. Die negative Menge steht für verkaufte Kontrakte. Basispreis und optionaler Schlusskurs gelten pro Stück in der angegebenen Währung.

```json
{
  "asOf": "2025-03-03",
  "positions": [
    {
      "portfolio": "00000000-0000-4000-8000-000000000001",
      "symbol": "EXAMPLE",
      "expiry": "2025-06-20",
      "right": "PUT",
      "strike": 50,
      "currency": "EUR",
      "quantity": -1,
      "multiplier": 100,
      "mark": 1.25
    }
  ]
}
```

Der Nominalwert im Beispiel beträgt 5.000 EUR. Der Marktwert der Short-Position zum angegebenen Kurs beträgt −125 EUR. Beides sind Werte zum Belegstichtag. Die Ansicht berechnet daraus keinen Handelserfolg.

## English summary

This experimental source branch combines desktop transaction tools, separate option premium cash flows, a preview-based reclassification of selected interest entries and a statement view for open short options. Only the first two changes have been submitted upstream. Use a disposable copy. Files containing premiums require experimental format 71 and cannot be opened in older versions. Paired clients can write to shared files. See the [server documentation](name.abuchen.portfolio.rest/README.md) for examples.

---

## Original project

# About

[Portfolio Performance](https://www.portfolio-performance.info): Track and evaluate the performance of your investment portfolio across stocks, cryptocurrencies, and other assets.

## Status

[![Build Status](https://github.com/portfolio-performance/portfolio/workflows/CI/badge.svg)](https://github.com/portfolio-performance/portfolio/actions?query=workflow%3ACI) [![Latest Release](https://img.shields.io/github/release/buchen/portfolio.svg)](https://github.com/portfolio-performance/portfolio/releases/latest) [![Release Date](https://img.shields.io/github/release-date/buchen/portfolio?color=blue)](https://github.com/portfolio-performance/portfolio/releases/latest) [![License](https://img.shields.io/github/license/buchen/portfolio.svg)](https://github.com/portfolio-performance/portfolio/blob/master/LICENSE)

[![LOC](https://sonarcloud.io/api/project_badges/measure?project=name.abuchen.portfolio%3Aportfolio-app&metric=ncloc)](https://sonarcloud.io/dashboard?id=name.abuchen.portfolio%3Aportfolio-app) [![Bugs](https://sonarcloud.io/api/project_badges/measure?project=name.abuchen.portfolio%3Aportfolio-app&metric=bugs)](https://sonarcloud.io/project/issues?id=name.abuchen.portfolio%3Aportfolio-app&resolved=false&types=BUG) [![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=name.abuchen.portfolio%3Aportfolio-app&metric=vulnerabilities)](https://sonarcloud.io/project/issues?id=name.abuchen.portfolio%3Aportfolio-app&resolved=false&types=VULNERABILITY) [![Code Coverage](https://sonarcloud.io/api/project_badges/measure?project=name.abuchen.portfolio%3Aportfolio-app&metric=coverage)](https://sonarcloud.io/component_measures?id=name.abuchen.portfolio%3Aportfolio-app&metric=Coverage)


## Links

* [Homepage](https://www.portfolio-performance.info)
* [Downloads](https://github.com/portfolio-performance/portfolio/releases)
* [Forum](https://forum.portfolio-performance.info/)
* [Manual](https://help.portfolio-performance.info/en)


## Contributing Source Code

* [Development setup](CONTRIBUTING.md#development-setup)
* [Project setup](CONTRIBUTING.md#eclipse-ide-setup)
* [Contributing code](CONTRIBUTING.md#contributing-code)
* [Images and Icons](CONTRIBUTING.md#images-and-icons)
* [Translations](CONTRIBUTING.md#translations)
* [Interactive Flex Query Importers](CONTRIBUTING.md#interactive-flex-query-importers)
* [PDF Importers](CONTRIBUTING.md#pdf-importers)
* [Trade Calendars](CONTRIBUTING.md#trade-calendars)


## Public GPG Key

Fingerprint: `E46E 6F8F F02E 4C83 5690 8458 9239 277F 560C 95AC`

* [OpenPGP](https://keys.openpgp.org/search?q=0xe46e6f8ff02e4c83569084589239277f560c95ac)
* [Ubuntu Keyserver](https://keyserver.ubuntu.com/pks/lookup?search=e46e6f8ff02e4c83569084589239277f560c95ac&fingerprint=on&op=index)


## License

Eclipse Public License
https://www.eclipse.org/legal/epl-v10.html
