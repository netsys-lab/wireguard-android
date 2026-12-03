# Manueller Pfad-Override

In den Flow-Details lässt sich für einen übersetzten SCION-Flow ein aktuell bekannter Pfad wählen. Die App verwendet das vorhandene Feld `trafficClass` aus der Flow-Liste. Native SCION- und IP-Flows bieten die manuelle Wahl nicht an.

Der Override gilt für die Flow-ID. Das Backend prüft den Flow und den Fingerabdruck in `wireguard-go/device/device.go` (`SetFlowPathOverride`). `wireguard-android/ui/src/main/java/com/wireguard/android/util/FlowPathProviderImpl.kt` reicht den Fehlercode an das UI weiter. Wenn ein Pfad inzwischen abgelaufen ist, aktualisiert das UI die Kandidaten und lässt die Auswahl geöffnet. Wenn der Flow verschwunden oder der Tunnel aus ist, schließt es die Auswahl.

Ein später ungültig gewordener, bereits gesetzter Override kann weiterhin als `stale` gemeldet werden. Die Pfadauswahl fällt in diesem Fall auf die Policy zurück. Details und Nachweise stehen in [F-027](../issues/F-027.md).
