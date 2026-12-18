# Pantrio – progetto Android (demo)

App Android di Pantrio, basata sulla logica di Smart Food Inventory (freezer.py): frigo, freezer e dispensa, prelievo parziale, storico dei finiti, export CSV, data rapida (15926 = 15-09-2026), più scadenze, ricette, lista della spesa, demo e abbonamento.
Lingue: italiano, inglese, spagnolo, francese, tedesco, portoghese, cinese (segue la lingua del telefono, si cambia dal menu in alto). I dati restano salvati sul telefono, senza server.

**Portare i dati dalla versione Flask:** in Pro > "Importa da Smart Food Inventory" incolla il contenuto di `freezer.json`.

## Ottenere l'APK con GitHub (senza installare niente)
1. Crea un repository nuovo su GitHub e carica tutto il contenuto di questa cartella (anche la cartella nascosta `.github`).
2. Apri la scheda **Actions**: parte da solo il workflow **Build APK** (oppure avvialo con *Run workflow*).
3. Dopo circa 3-5 minuti, apri l'esecuzione finita e scarica **Pantrio-apk** in fondo alla pagina: dentro c'è `app-release.apk`.
4. Copialo sul telefono e installalo (Android chiede di consentire l'installazione da origini sconosciute).

## Con Android Studio
Apri la cartella con *File > Open*, attendi la sincronizzazione Gradle, poi *Build > Build App Bundle(s) / APK(s) > Build APK(s)*.

## Prima di pubblicare sul Play Store
- L'APK è firmato con la chiave di debug: va bene per provarlo, non per il Play Store. Crea una chiave di caricamento e genera un **AAB** (`./gradlew bundleRelease`).
- Gli abbonamenti nella demo sono simulati. Per quelli veri servono Google Play Billing (abbonamento mensile ed annuale con 14 giorni di prova configurati in Play Console) e un piccolo collegamento tra la pagina e il codice Java.
- Il pacchetto (`applicationId`) è `pantrio.app`, già registrato in Play Console: non va cambiato.
