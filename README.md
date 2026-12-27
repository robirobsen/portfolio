# Portfolio Performance RM Edition

Dieser experimentelle Fork erweitert die Desktop-App von [Portfolio Performance](https://github.com/portfolio-performance/portfolio). Der Zweig [integration/desktop](https://github.com/robirobsen/portfolio/tree/integration/desktop) enthält die hier beschriebenen Änderungen. [master](https://github.com/robirobsen/portfolio/tree/master) bleibt der Vergleichsstand des Originals.

**Bitte nur mit einer separaten Dateikopie testen.** Dateien mit Optionsprämien benötigen mindestens Format 71. Manuelle Rückstellungen erfordern Format 72, die automatische Berechnung mit separater Historie erfordert Format 73. Für getrennte Stichtage je Depot und die Einrichtung von Rückstellungen in der App gilt Format 74. Reines Anzeigen ändert den Versionsbedarf nicht. Diese Formate sind experimentell. Ältere Programme können die Datei dann nicht mehr öffnen. Die offiziellen Downloads und Updates enthalten die Änderungen dieses Forks nicht. Es gibt hier derzeit Quellcode, kein eigenes Installationspaket.

## Was ist neu?

| Funktion | So verwendest du sie | Stand |
| --- | --- | --- |
| Buchungen über REST und MCP | Buchungen lesen, anlegen, ersetzen oder löschen. Einen Stapel erst prüfen und anschließend mit der ID der Vorschau übernehmen. | [Vorschlag #6562](https://github.com/portfolio-performance/portfolio/pull/6562) |
| Optionsprämien | Erhaltene und gezahlte Prämien getrennt von Zinsen und Gebühren erfassen und im Zahlungsbericht auswerten. | [Vorschlag #6563](https://github.com/portfolio-performance/portfolio/pull/6563) |
| Frühere Zinsbuchungen umstellen | Mit `pp_reclassify_option_premiums` bis zu 200 einzeln belegte Einträge prüfen und gemeinsam umstellen. Buchungskennung, Notiz, Konto, Datum und Betrag bleiben erhalten. | Nur im Fork |
| Automatische Rückstellungen | Offene Short-Puts und zugeordnete Cashkonten auswerten. Im Bereich Derivate den Bedarf, die Historie und das Vermögen vor und nach Abzug vergleichen. | Nur im Fork |
| Offene Optionen | Unter **Berichte → Performance → Derivate** die gemeldeten Short Calls und Short Puts für alle Depots oder ein einzelnes Depot ansehen. | Nur im Fork |
| Scalable Capital | Über **Online** oder das Symbol im Ansichtskopf [Bestände und Geldsaldo abgleichen](#scalable-capital) und ausgewählte neue Buchungen übernehmen. | [Vorschlag #6566](https://github.com/portfolio-performance/portfolio/pull/6566) |
| Abgleich vorbereiten | Markierte Buchungen oder Scalable-Abweichungen in einer lokalen Vorschau für ChatGPT oder Claude zusammenstellen. | Nur im Fork |
| DivvyDiary | Das Symbol öffnet die Einrichtung, falls im aktiven Profil der Schlüssel fehlt. Bei eingerichtetem Zugang öffnet sich die bisherige Depotwahl. | Nur im Fork |
| IBKR synchronisieren | Activity-Flex-Bericht mit Konten, Buchungen und Beständen abgleichen. Nach bestätigter Zuordnung ist die automatische Übernahme beim Abruf möglich. | Nur im Fork |
| IBKR-Positionsimport | Über **IBKR… · Offene Positionen** den vollständigen Short-Optionsbestand eines Depots per Flex Web Service, Flex-XML oder Activity-CSV prüfen und übernehmen. | Nur im Fork |
| Fälligkeiten | Pro Depot und Verfallstag Kontrakte, Put-Verpflichtung, zusätzlichen und kumulierten Bedarf prüfen. | Nur im Fork |
| Rückstellungen einrichten | Je Depot Geldkonten, Zielwährung und Gültigkeitsdatum festlegen. | Nur im Fork |

Die drei Vorschläge können unabhängig voneinander geprüft werden. Der Scalable-Vorschlag enthält nur den Import aus dem Menü **Online**. Die zusätzlichen Symbole und der Assistentendialog gehören zur RM Edition. Der Titel und der Dialog **Über Portfolio Performance** kennzeichnen die RM Edition. Für den lokalen Server gibt es eine [Anleitung mit Beispielen](name.abuchen.portfolio.rest/README.md), den [REST-Vertrag](name.abuchen.portfolio.rest/openapi.yaml) und die [MCP-Werkzeuge](name.abuchen.portfolio.rest/mcp-tools.json).

**Zugriff und Buchungskontrolle.** Ein freigeschalteter Client kann in der freigegebenen Datei auch schreiben. Nur vertrauenswürdige Clients mit Testdateien koppeln. Die Umstellung prüft die angegebene Belegreferenz auf Vorhandensein. Den fachlichen Belegabgleich musst du vorab durchführen. Echte Zinsen und gesonderte Gebühren bleiben außerhalb der Auswahl. Änderungen werden in der Desktop-App gespeichert.

## Scalable Capital

1. Die [offizielle Scalable CLI](https://github.com/ScalableCapital/scalable-cli) separat installieren und im Scalable-Webkonto unter **Profil → Sicherheit → Agentic Investing** die CLI freigeben. Getestet mit Version 1.5.1 auf macOS. PP erkennt unter anderem `Sc.app` in den beiden Programme-Ordnern. Für andere Installationsorte den absoluten Pfad zur ausführbaren Datei über die JVM-Option `-Dportfolio.scalable.executable=/absoluter/pfad/sc` angeben.
2. Die gewünschte Datei öffnen. **Scalable Capital** in der Symbolleiste oder **Online → Von Scalable Capital importieren…** wählen. Falls nötig, die Geräteanmeldung selbst bei Scalable bestätigen. PP verlangt eine Sitzung mit `--local-read-only` und ruft keine Orderfunktionen auf. Die lokale Sperre ändert die serverseitigen Rechte nicht. Scalable MCP wird dafür nicht benötigt. Eine Testsitzung danach mit `sc logout` beenden.
3. Persönliches Scalable-Depot, Zieldepot mit EUR-Referenzkonto und Startdatum wählen. **Abrufen und prüfen** lädt den aktuellen Geldsaldo und die Stückzahlen. Das Startdatum begrenzt die Bewegungen. Die CLI unterstützt derzeit [keine Kinderdepots](https://github.com/ScalableCapital/scalable-cli/releases/tag/v1.4.0).
4. In der Vorschau Abweichungen prüfen. PP erkennt auch bereits auf mehrere Ausführungen verteilte Buchungen. Nur eindeutig zugeordnete, abgeschlossene EUR-Geschäfte mit ausreichenden Betragsangaben lassen sich auswählen. Dazu gehören Käufe und Verkäufe bekannter Wertpapiere, Ausschüttungen, Zinsen und Gebühren. Neue Wertpapiere, Fremdwährungen, Umbuchungen, Stornos, Kryptowerte und unklare Fälle gesondert klären.
5. Die neuen Zeilen auswählen, Quelle und Ziel bestätigen und **Importieren** wählen. Anschließend die Datei speichern. Die Vorschau allein ändert keine Buchungen. Der Abruf startet nur auf Anforderung.

## Abgleich vorbereiten

**Online → Abgleich vorbereiten…** öffnet die lokale Auswahl für ein Depot oder Konto. Lege den Zeitraum fest und markiere nur die benötigten Zeilen. In der Scalable-Vorschau zeigt derselbe Button offene Abweichungen. Die Auswahl im Assistenten ändert die Importauswahl nicht.

Die Vorschau enthält standardmäßig Datum, Art und Status der ausgewählten Zeilen, soweit vorhanden. Beträge und Stückzahlen sowie ISIN lassen sich separat freigeben. Namen, Kontonummern, Buchungsnotizen und Zugangsdaten bleiben außerhalb des Auftrags. Im diskreten Modus bleiben Beträge und Stückzahlen ausgeblendet.

Prüfe den Text und kopiere ihn bei Bedarf in die Zwischenablage. **ChatGPT** und **Claude** öffnen nur die jeweilige Website. Erst wenn du den Text selbst einfügst und sendest, erhält der gewählte Dienst den Auftrag. Die Funktion benötigt keinen KI-API-Schlüssel.

Die RM Edition nutzt die vorhandene Werkzeugleiste der Ansicht für Scalable, DivvyDiary und die Vorschau. Die öffentliche Version verwendet ein neutrales Importsymbol. Für eine lokale Variante lässt sich vor dem Build die Ressource `name.abuchen.portfolio.ui/icons/logos/scalable-capital.svg` durch eine 16 × 16 Pixel große SVG-Datei ersetzen.

## Rückstellungen unter Derivate

In einer dafür eingerichteten Datei zeigt **Berichte → Performance → Derivate** die offenen Positionen und den **Rückstellungsverlauf**. Unter **Rückstellungen einrichten** wählst du nach dem ersten Positionsimport das Depot, ein oder mehrere Geldkonten, die Zielwährung und das Gültigkeitsdatum. Jedes Geldkonto kann am selben Tag nur einem Depot zugeordnet sein. Ein Wechsel erhält die bisherige Historie in der jeweiligen Währung. Bei mehreren eingerichteten Depots wähle für den Verlauf oben ein einzelnes Depot. Für den Vergleich vor und nach Abzug zählt das Gesamtvermögen der Datei am Berechnungstag. Die reguläre Rendite und die Kontosalden enthalten keinen Planungsabzug.

Bei offenen Short-Puts entspricht der Bedarf der positiven Differenz zwischen der Summe der Ausübungspreise mal Kontraktzahl mal Multiplikator und dem saldierten Guthaben. Ein negativer Geldsaldo erhöht die Deckungslücke. Ohne offene Puts beträgt der Bedarf null. Calls bleiben getrennt. Das ist eine eigene Planungsgröße. Der Broker kann andere Sicherheiten verlangen.

- Ein vollständiger neuer Positionsbestand oder eine Buchung auf den zugeordneten Konten löst eine Neuberechnung für den betreffenden Tag aus. PP berücksichtigt die jeweiligen Währungen und die zum Stichtag verfügbaren Kurse. Reine Kursschwankungen erzeugen keine täglichen Bewegungen.
- Bei einer Änderung der offenen Kontrakte ist ein neuer vollständiger Derivatebestand erforderlich. Ein Tagesbestand kann korrigiert werden. Frühere Stichtage bleiben erhalten. Nach ungeklärtem Verfall erscheint ein Hinweis. Fehlende Wechselkurse werden nicht als 1:1 angenommen.
- Die Übernahme bereits gebuchter manueller Rückstellungen aus einem älteren Nebenbuch erfordert eine geprüfte Zuordnung von Depot, Konten, Währung und historischen Beträgen im Datenmodell über `ReserveLedger.migrate`. Der Einrichtungsdialog migriert keine manuellen Buchungen. Der bisherige Verlauf bleibt mit Buchungskennungen, Notizen und Bezugsdaten erhalten. Nur Positionen nach Abschluss des übernommenen Zeitraums aktualisieren die Projektion.
- Für bestehende Dateien ohne Automatik bleiben die manuellen Buchungsarten und die Zahlungsanalyse verfügbar. In Dateien mit Automatik sperrt die RM Edition zusätzliche manuelle Rückstellungen über die Buchungsmenüs, CSV, REST und MCP.

Im Reiter **Fälligkeiten** wird der verfügbare Saldo je Depot einmal auf die Short-Puts in zeitlicher Reihenfolge verteilt. Der Mehrbedarf einer Zeile ist die zusätzliche Finanzierung für diesen Termin. Die letzte kumulierte Summe entspricht bei vollständigen Daten dem Rückstellungsbedarf. Beträge in unterschiedlichen Währungen und kumulierte Zeilen dürfen nicht addiert werden.

## IBKR synchronisieren

Unter **Berichte → Performance → Derivate → IBKR synchronisieren** das Zieldepot und den **IBKR Flex Web Service** oder eine lokale Activity-Flex-XML wählen. Bei eingerichteter Rückstellung gelten deren zugeordnete Geldkonten, jeweils genau eines pro Währung. Sonst dient das Referenzkonto des Depots als Ziel. Das Programm legt keine fehlenden Wertpapiere oder Konten an.

1. In der [Activity Flex Query](https://www.ibkrguides.com/clientportal/performanceandstatements/activityflex.htm) ein Konto und XML wählen. Benötigt werden **Trades** auf Ausführungsebene, **Cash Transactions** im Detail, **Cash Report** mit dem Endsaldo je Währung sowie **Open Positions** als vollständige Zusammenfassung ohne Symbolfilter. Alle Detailfelder einschließlich Kennungen, Kosten, Multiplikator und ISIN einbeziehen. Option Exercises, Assignments and Expirations, Überträge und Kapitalmaßnahmen als zusätzliche Kontrollabschnitte auswählen. Als Datumsformat dient `yyyyMMdd`, als Zeitformat `HHmmss`. Für aufeinanderfolgende Abrufe einen überlappenden Berichtszeitraum wählen.
2. Die eigene Abfrage-ID eingeben. Auf dem Mac kann der Nutzer für das gewählte Depot den gespeicherten Token der Positionsabfrage ausdrücklich auch für diese Abfrage freigeben. Die gesonderte Speicheroption sichert ihn erst nach Prüfung des vollständigen Berichts. Die Abfrage-ID bleibt lokal in den Einstellungen der geöffneten Datei.
3. **Vorschau** zeigt Buchungen, Salden je Währung, Bestände nach ISIN und die offenen Short-Optionen. Die erste Bestätigung ordnet die Berichtsquelle dem Depot und seinen Konten zu. Übernommen werden die als neu erkannten Buchungen und der Positionsstand zusammen. Bereits vorhandene sowie unklare Vorgänge bleiben unberührt. Bei abweichenden Kontosalden oder Stückzahlen ist die Übernahme gesperrt.
4. **Eindeutige Buchungen automatisch übernehmen** gilt für den gestarteten Abruf. Bei unklaren Vorgängen, weggefallenen Kontrakten oder geändertem Multiplikator öffnet sich die Vorschau. Alte Stände, Lücken seit der letzten Synchronisierung und fremde Quellen sind gesperrt. Die Datei anschließend wie gewohnt in PP speichern. Es gibt keinen Zeitplan und keinen Auftrag an den Broker.

Bei Short-Optionen erfasst die RM Edition erhaltene oder gezahlte Prämien und Provisionen separat. Ein Verfall erzeugt keine neue Prämie. Aktiengeschäfte enthalten bereits die zugeordneten Kosten. Unklare Stornos, Kapitalmaßnahmen und Überträge sind einzeln zu prüfen. Rückstellungen berechnet die RM Edition aus dem gemeldeten Bestand und den zugeordneten Konten. Ein einzelner Bericht liefert nur den Endbestand seines Zeitraums.

## Derivatebestand importieren

### IBKR für ein Depot

1. **Berichte → Performance → Derivate → IBKR… · Offene Positionen** öffnen und das Zieldepot prüfen. Ein Bericht darf nur ein Konto enthalten. Filter, die offene Optionen ausblenden, vor dem Export entfernen.
2. Einen vollständigen **Activity-CSV** im unterstützten deutschen oder englischen Berichtsformat oder eine **Flex-XML** auswählen. Für einen direkten Abruf den **IBKR Flex Web Service** auswählen und Abfrage-ID und Flex Token eingeben. Die App fordert den Bericht erst nach Bestätigung an. Standardmäßig gilt der Token für diesen Abruf. [Anleitung von IBKR](https://www.interactivebrokers.com/docs/web-api/flex-web-service/using-flex-web-service/generate-the-report)
3. Für Flex eine Activity-Abfrage in XML mit **Open Positions** und Detailstufe **SUMMARY** verwenden. Der Bericht muss Konto und Stichtag sowie Anlageklasse, Basiswert, Währung, Verfall, Put/Call, Strike, Multiplikator und Positionsmenge enthalten. Der Schlusskurs ist optional. Ein Bericht ohne Positionsabschnitt genügt nicht. Für die Bestätigung eines leeren Bestands eine ausdrückliche vollständige Meldung verwenden.
4. Neue, geänderte und fehlende Positionen in der Vorschau vergleichen. Erst nach Bestätigung wird der Stand des gewählten Depots ersetzt. Andere Depots behalten ihre Stichtage. Ein fehlender Kontrakt kann zurückgekauft, verfallen oder zugeteilt worden sein. Den Grund anhand der Abrechnung prüfen. Der Import erzeugt keine Prämien, Käufe oder Verkäufe.

Den Kontraktmultiplikator im Abschnitt [Open Positions](https://www.ibkrguides.com/reportingreference/reportguide/open%20positionsfq.htm) als **Multiplier** auswählen. Für die Flex-Abfrage das Datumsformat `yyyyMMdd` verwenden. Der direkte Abruf in PP benötigt eine eigene Freigabe für den [Flex Web Service](https://www.ibkrguides.com/clientportal/performanceandstatements/flex-web-service.htm). Eine Anmeldung bei einem KI-Assistenten stellt diese Verbindung nicht her.

Wer pro Depot eine feste Abfrage verwendet, kann die Abfrage-ID lokal in den VM-Optionen mit `-Dportfolio.ibkr.query.<Depot-UUID>=<Abfrage-ID>` vorbelegen. Beim Depotwechsel wird ein bereits eingetippter Token gelöscht. Den Token ausschließlich im geschützten Eingabefeld des Dialogs verwenden.

Auf dem Mac kann die RM Edition den Flex-Token im Schlüsselbund speichern. Dazu beim ersten Abruf **Token nach erfolgreichem Abruf im Mac-Schlüsselbund speichern** wählen. Erst wenn die App den Bericht erfolgreich gelesen und geprüft hat, speichert sie den Token für das gewählte Depot und die Abfrage-ID. Die Bestandsübernahme erfordert eine eigene Bestätigung. Beim nächsten Abruf ist **Token aus dem Mac-Schlüsselbund verwenden** vorausgewählt. Zum Ersetzen diese Auswahl aufheben, den neuen Token eingeben und das Speichern wieder einschalten. In der Schlüsselbundverwaltung heißt der Eintrag `Portfolio Performance RM Edition - IBKR Flex`.

### JSON für alle Depots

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

This experimental source branch combines desktop transaction tools, separate option premium cash flows, internal reserves, a preview-based reclassification of selected interest entries and a statement view for open short options. The Scalable Capital toolbar action uses the official CLI in local read-only mode to reconcile personal broker holdings and cash and preview eligible EUR transactions. Confirm the destination and selected rows before importing. Junior portfolios are currently unsupported. Transaction tools, option premium cash flows and the standalone Scalable import have separate upstream proposals. The RM Edition can also prepare an optional local reconciliation prompt. It does not send data to ChatGPT or Claude. Use a disposable copy. Premiums require experimental format 71, manual reserves require format 72 and the automatic reserve history requires format 73. Portfolio-specific imports and account settings require format 74. Use the IBKR Flex Web Service, Flex XML or an Activity CSV for one portfolio. Review the changes before replacing positions. JSON replaces all portfolios. The maturity view applies cash once per portfolio in expiry order. With a configured plan, new dated short-option statements and cash changes recalculate put funding requirements independently of account balances and returns. Older versions cannot open these files. Paired clients can write to shared files. See the [server documentation](name.abuchen.portfolio.rest/README.md) for examples.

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
