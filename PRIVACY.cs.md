# Zásady ochrany osobních údajů FieldTick

*Datum účinnosti: 26. 12. 2026. Další jazyky: [English](PRIVACY.md), [Slovenčina](PRIVACY.sk.md).*

**Stručně: FieldTick o vás neshromažďuje žádné údaje. Nejsou zde žádné účty, analytika, reklamy ani hlášení o pádech a vývojář neprovozuje žádný server, na který by aplikace cokoli posílala.**

Tyto zásady se týkají mobilní aplikace FieldTick a aplikace FieldTick pro hodinky Wear OS („FieldTick“, „aplikace“).

## 1. Co zůstává ve vašem zařízení

Vše, co zaznamenáte nebo nastavíte, se ukládá pouze ve vašem telefonu (živé hodnoty a alarmy se zobrazují také na spárovaných hodinkách):

- měření, trasy, záznamy, spektra, nálezy, poznámky, hlasové poznámky, vzorky hornin a fotografie;
- nastavení, uložené detektory a jejich konfigurace;
- polohy použité k vytvoření tras a umístění nálezů na mapě a, má-li telefon barometr, jeho údaj o tlaku vzduchu během záznamu (používá se jen pro výškový profil).

Vývojář nic z toho nevidí. Z vašeho zařízení data odejdou pouze tehdy, když je **vy** exportujete, sdílíte nebo zálohujete (například „Sdílet zálohu…“, „Uložit do…“, export nebo sdílení v systému Android), a to do aplikace či místa, které **vy** zvolíte. Jakmile soubor předáte jiné aplikaci nebo službě, platí její vlastní zásady ochrany osobních údajů.

**Volitelná diagnostika.** Pokud zapnete *Zachytávat surová data* (Nastavení › Diagnostika, ve výchozím stavu vypnuto) nebo vytvoříte ZIP s hlášením chyby, ukládají se i tyto soubory pouze ve vašem zařízení. Opustí jej, jen pokud je sami sdílíte.

**Záznamy o pádech.** Pokud FieldTick (nebo jeho aplikace pro hodinky) spadne nebo přestane odpovídat, uloží do svého soukromého úložiště v daném zařízení krátký záznam o pádu: čas, verzi aplikace a Androidu, model zařízení, výpis zásobníku a poslední řádky vlastního logu spojení, bez poloh, sériových čísel detektorů, poznámek a jmen. Nic se nikam neodesílá a nepoužívá se žádná služba pro hlášení pádů. Když na telefonu vytváříte hlášení o chybě, telefon si od vašich spárovaných hodinek vyžádá záznamy jejich aplikace přes spojení mezi nimi (v Nastavení › Diagnostika je také uvidíte a můžete je smazat); putují jen mezi vašimi hodinkami a telefonem. Záznamy opustí vaše zařízení, jen pokud při dalším spuštění (nebo v Nastavení › Diagnostika) klepnete na *Sdílet* a sami zvolíte, kam hlášení chyby poslat. Můžete je tam kdykoli smazat nebo vypnout nabídku hlášení.

**Nahlášení na GitHubu (volitelné).** Nastavení › Nápověda a zpětná vazba, O aplikaci, výzva po pádu a Nastavení › Diagnostika nabízejí *Nahlásit na GitHubu*. Vždy to spouštíte vy a aplikace sama nic neodesílá: uloží ZIP s hlášením chyby do složky Stažené soubory a ve vašem prohlížeči otevře formulář GitHubu předvyplněný jen neosobními údaji (verze a typ sestavení aplikace, verze Androidu, značka a model telefonu a model, firmware a typ připojení detektoru). O odeslání formuláře i o připojení ZIPu rozhodujete vy. GitHub je třetí strana, která vyžaduje účet; to, co tam zveřejníte, je veřejné a platí zásady ochrany osobních údajů GitHubu.

**Žádost o podporu detektoru (volitelné).** *Požádat o podporu detektoru* (Nastavení › Nápověda a zpětná vazba) umožňuje zaznamenat, jak se nepodporovaný detektor „baví“, aby pro něj šel napsat ovladač. Spustí se teprve tehdy, když vyberete zařízení a na první obrazovce souhlasíte. Aplikace vypíše zařízení kolem vás přes Bluetooth, USB a místní síť (oprávnění ke skenování Bluetooth je deklarováno „nikdy pro polohu“), připojí se k tomu, které vyberete, a jen naslouchá: přečte standardní informace (název zařízení, model, firmware), zapne oznamování detektoru a zhruba půl minuty zaznamenává přijatá surová data, spolu s akcemi, které označíte („stisknuto tlačítko“). Detektoru neposílá žádné příkazy ani data. Adresy Bluetooth, sériová čísla, adresy IP, e-mailové adresy a souřadnice se ve vašem telefonu nahradí kódy nebo vynulovanými bajty a kontrolní obrazovka ukáže přesně to, co ZIP obsahuje; každou volitelnou část (surová data, značky, poznámky) můžete vypnout. Neshromažďuje se poloha, fotografie, kontakty ani jména. Dokud nestisknete *Nahlásit na GitHubu*, nic telefon neopustí: aplikace uloží ZIP do složky Stažené a otevře formulář v prohlížeči a soubor přiložíte sami (nebo zvolíte *Sdílet jinam* či *Uložit na později*; uložené záznamy zůstanou 30 dní v soukromém úložišti aplikace a pak se smažou, krátce předtím přijde upozornění). Na to, co zveřejníte na GitHubu, se vztahují jeho vlastní zásady.

## 2. Co aplikace nedělá

Žádné reklamy, žádné analytické ani sledovací knihovny, žádné odesílání hlášení o pádech, žádné uživatelské účty ani přihlašování, žádný prodej či sdílení osobních údajů, žádné profilování. Aplikace neobsahuje žádný kód, který by posílal data vývojáři.

## 3. Síťová spojení, která aplikace může navázat

Tato spojení vedou přímo z vašeho zařízení ke jmenované službě. Nevedou přes vývojáře. Jako každý webový požadavek prozradí každé z nich službě IP adresu vašeho zařízení a u map a komunitních dat také oblast, kterou si prohlížíte (souřadnice dlaždic nebo obdélníku). Aplikace se představuje jen obecným identifikátorem „FieldTick/<verze>“; neposílá žádný identifikátor účtu, zařízení ani reklamní identifikátor.

| Kdy | Cíl | Co se odesílá |
|---|---|---|
| Prohlížíte mapu | Servery mapových dlaždic a terénu: OpenFreeMap (tiles.openfreemap.org), terénní dlaždice AWS Open Data (s3.amazonaws.com) a u volitelných vrstev snímků a LiDARu, které zapnete, OpenTopoMap, EOX, ČÚZK, GKÚ/ÚGKK SR, Freemap Slovakia (jen když je LiDAR služba GKÚ nedostupná), GUGiK, BKG, basemap.at, Lechner Knowledge Center, GURS, swisstopo, IGN (Francie a Španělsko), Digitaal Vlaanderen, SPW Valonsko, britská Environment Agency, AHN (Esri Nederland) a Autonomní provincie Bolzano – Jižní Tyrolsko | Souřadnice dlaždic zobrazené oblasti |
| V plánovači prohledávání stisknete „Získat výšky pro tuto oblast“ | Státní výškové služby, jejichž pokrytí oblast obsahuje, jedna po druhé, dokud některá neodpoví daty (ČÚZK, AHN/Esri Nederland, IGN Francie, GUGiK Polsko, IGN Španělsko; poblíž hranice se může jako první zeptat služba sousedního státu a nevrátí nic) a, kde žádná neodpoví, terénní dlaždice AWS Open Data (s3.amazonaws.com) | Obdélník (bounding box) oblasti, kterou plánujete (asi o 40 m širší než oblast), tedy poloha zadaná souřadnicemi v požadavku. Jeden požadavek na oblast; odpověď se uloží do vašeho zařízení a aplikace se znovu neptá, dokud o to nepožádáte. Nic o vás ani o vašich nálezech se neodesílá |
| Sami stáhnete oblast offline mapy | Stejné servery dlaždic | Požadavky na dlaždice zvolené oblasti |
| Spustíte offline balíček (Offline mapy › Offline balíčky) | Servery dlaždic mapy a terénu, jejichž podmínky offline uložení povolují (obrazovka balíčku uvádí poskytovatele, kteří jsou vynecháni, a proč), výškové služby plánovače prohledávání a komunitní zdroje, které jste zapnuli (pouze čtení) | Obdélník zvolené oblasti ve formě požadavků na dlaždice, požadavku na výšky a požadavku na oblast mapy. Jen na vaše klepnutí; aplikace se znovu neptá, dokud nestisknete Aktualizovat. Nic o vás ani vašich nálezech se neodesílá a seznam balíčků zůstává ve vašem zařízení |
| Otevřete komunitní vrstvu | Žhavá místa (mapa.zhavamista.cz) a Safecast (api.safecast.org), pouze čtení | Oblast mapy (obdélník), kterou si prohlížíte. Aplikace z těchto služeb pouze čte, vaše měření na ně nenahrává |
| V hledání na mapě píšete s *hledáním míst na internetu* (karta Mapa › Hledání, ve výchozím stavu zapnuto, jeden přepínač v panelu hledání) | Photon (photon.komoot.io, provozuje komoot, data OpenStreetMap); pouze po stisknutí klávesy hledání a po neúspěšném prvním dotazu Nominatim (nominatim.openstreetmap.org, OpenStreetMap Foundation) | Napsaný text (tři a více znaků, odesílá se po krátké pauze v psaní), střed zobrazené mapy kvůli seřazení blízkých míst nahoru a jazyk systému. Žádný identifikátor účtu, zařízení ani reklamní identifikátor a ne vaše poloha GPS, pokud na ní není mapa vystředěna. Výsledky se ukládají jen v paměti. Po vypnutí přepínače nic z toho, co napíšete, zařízení neopustí: vestavěný seznam míst (GeoNames, CC BY 4.0), vaše nálezy a importované vrstvy se hledají offline |
| Otevřete **krátký mapový odkaz** sdílený do FieldTick (maps.app.goo.gl, goo.gl/maps, mapy.cz/s/…, osm.org/go/…) a potvrdíte *Zjistit* | Google, Seznam (Mapy.cz) nebo OpenStreetMap, podle toho, komu odkaz patří | Jediný požadavek na ten odkaz, až po vašem potvrzení. Služba uvidí internetovou adresu telefonu a který odkaz to byl; FieldTick neposílá cookies, účet ani identifikátor zařízení, nenechává sledovací parametry a odkaz neukládá. Bez potvrzení se nic neodesílá: polohy z odkazů `geo:`, Plus kódy, souřadnice a dlouhé odkazy Map Google, Mapy.cz a OpenStreetMap se čtou v telefonu. Krátké odkazy za vás může zjistit i GeoShare |
| Zvolíte *Sdílet polohu* u nálezu, bodu trasy nebo libovolného bodu na mapě | Aplikace, kterou vyberete (Mapy Google, Mapy.cz, mapová aplikace pro `geo:` jako OsmAnd nebo GeoShare, messenger, schránka) | Souřadnice (a název místa), které jste zvolili, jako odkaz nebo text, předané té aplikaci systémem Android; u soukromého nebo skupinového nálezu nejprve zvolíte přesnou nebo přibližnou polohu (rozostřenou podle nastavení) a FieldTick sám nic neodesílá |
| Zapnete integraci MQTT / Home Assistant | MQTT broker, který **vy** nastavíte | Hodnoty, alarmy, nálezy a pokud to vaše nastavení zahrnuje i poloha, s přihlašovacími údaji, které zadáte (v zařízení uložené šifrovaně) |
| Zapnete integraci přes broadcast Androidu | Jiné aplikace ve vašem telefonu (Tasker, MacroDroid, aplikace Home Assistant, …) | Hodnoty a alarmy jako lokální broadcasty Androidu, které zařízení neopustí |
| Připojíte detektor | Detektor přes Bluetooth LE, USB, zvukový vstup nebo místní síť (LAN/Wi-Fi) | Příkazy detektoru; internet se nepoužívá |
| Použijete *Požádat o podporu detektoru* | Nepodporovaný detektor, který vyberete, přes Bluetooth LE, klasický Bluetooth, USB nebo místní síť | Jen standardní čtení a odběr oznámení (žádné příkazy ani data); záznam zůstane v telefonu, dokud ho nesdílíte, internet se nepoužívá |
| Vytisknete štítek na vzorek na tiskárně Brother | Tiskárna, kterou **vy** nastavíte v Nastavení › Tiskárny, přes vaši místní síť (surový port 9100) nebo Bluetooth | Štítek jako rastrový obrázek a příkazy tiskárny, přímo z telefonu do tiskárny; internet se nepoužívá. Štítek ukazuje jen údaje, které zaškrtnete; poloha je vypnutá, dokud ji nezapnete |
| Používáte aplikaci pro hodinky Wear OS | Vaše spárované hodinky přes Wearable Data Layer ve službách Google Play | Živé hodnoty, alarmy a nastavení, přímo mezi vašimi zařízeními |
| Vytvoříte skupinu nebo se k ní připojíte a začnete společnou vycházku | Telefony přátel ve vaší skupině, přímo přes Bluetooth/Wi-Fi (Nearby ve službách Google Play) nebo vaši místní síť | Vaše poloha, dávkový příkon a nálezy nastavené jako skupinové nebo sdílitelné (nálezy nastavené jako soukromé se nikdy neodesílají) s malým náhledem jejich fotografií (nejvýše 640 px, bez údajů fotoaparátu); celá fotografie se odešle jen na žádost přítele a ve výchozím stavu jen přes Wi-Fi nebo hotspot. Pokud nemáte spuštěný detektor, můžete sdílet jen svou polohu. Vše je šifrované od odesílatele k příjemci klíči, které mají jen členové skupiny. Nikdy neprochází vývojářem ani žádným serverem; vlastní zpracování Nearby službami Google Play je záležitostí Googlu a vidí jen šifrovaná data. Přátelé smějí vaše nálezy a trasy odeslat na veřejná místa (například Žhavá místa) jen tehdy, když zapnete „Povolit přátelům veřejně sdílet mé nálezy a trasy“ (ve výchozím stavu vypnuto) |
| Pouze sestavení mimo Google Play (sideload): instalujete aplikaci do hodinek z telefonu | Vaše hodinky přes ladění po Wi-Fi v místní síti | Balíček aplikace pro hodinky |

Volitelná přímá synchronizace s Diskem Google není součástí standardního sestavení. Sestavení s touto volbou odesílá zálohu, o kterou požádáte, na váš vlastní Disk Google; přihlášení zajišťuje Google.

**Výsledky skupin v záloze:** po skončení výpravy FieldTick uloží do telefonu její shrnutí (zobrazovaná jména a barvy členů, nálezy, které se rozhodli sdílet, a součty, například ušlou vzdálenost a pokrytou plochu), abyste si mohli prohlédnout minulé žebříčky. Záložní soubor, který vytvoříte a sdílíte, obsahuje tato shrnutí ve zúžené podobě: zobrazovaná jména a barvy členů, jejich součty (vzdálenost, doba, pokrytá plocha) a počet nálezů, které každý z přátel sdílel, a vaše vlastní nálezy celé. Zobrazovaná jména přátel v záloze zůstávají, aby obnovené žebříčky dál ukazovaly, kdo je kdo; záloha míří jen tam, kam ji pošlete. Nálezy přátel jsou v něm jen započítány: jejich názvy, polohy a dávkové příkony v záloze nejsou, stejně jako trasy, polohy a fotografie přátel, klíče skupiny a vaše skupinová identita. Nález přítele, který jste si *ponechali*, je vaše vlastní kopie a zálohuje se jako ostatní vaše nálezy. Záloha míří tam, kam **ji sami** pošlete (například na váš vlastní Disk Google přes sdílení v Androidu nebo výběr souboru). *Export* žebříčku sdílí CSV nebo obrázek jen s aplikací, kterou vyberete, a nikdy neobsahuje nálezy, které jste ponechali soukromé.

**Přenos do nového telefonu:** cloudová záloha Androidu je pro FieldTick vypnutá a FieldTick také říká přenosu mezi zařízeními (při nastavení nového telefonu), aby z aplikace nic nekopíroval. Kdyby telefon databázi aplikace přesto zkopíroval, FieldTick z ní při prvním spuštění smaže data přátel ze skupin, protože klíče k nim starý telefon nikdy neopustí. Vlastní data do nového telefonu přenesete zálohou aplikace (*Nastavení › Záloha*) a jejím obnovením tam.

## 4. Oprávnění a proč je aplikace žádá

Oprávnění se žádají při použití příslušné funkce a většina je volitelná.

- **Zařízení v okolí / Bluetooth (vyhledávání, připojení):** nalezení detektoru a komunikace s ním. Oprávnění k vyhledávání je deklarováno jako „nikdy pro určení polohy“.
- **Poloha (přesná a přibližná):** záznam trasy, označení míst nálezů a zobrazení vaší polohy na mapě. Zůstává v zařízení.
- **Mikrofon:** (1) pro detektory se zvukovým vstupem, které počítají impulzy na mikrofonu nebo linkovém vstupu: zvuk se v paměti analyzuje kvůli impulzům a nikdy se nenahrává ani neodesílá; (2) pro **hlasové poznámky** u nálezů: mikrofon se používá jen během nahrávání (tlačítko, které stisknete, nejvýše 2 minuty) a jen tehdy, když je aplikace na obrazovce. Nahrávka se uloží jako soubor do soukromého úložiště aplikace a nikam neodchází, pokud ji **sami** nezahrnete do zálohy nebo při sdílení výletu nezaškrtnete „Zahrnout hlasové poznámky“. Volitelná akce *Přepsat* používá výhradně rozpoznávání řeči přímo v telefonu (nikdy síťové rozpoznávání), takže zvuk telefon neopouští; pokud telefon rozpoznávání nemá, akce se nezobrazí. Při nahrávání nebo přehrávání hlasové poznámky aplikace pozastaví vlastní tikání a běžné hlasové hlášení (alarmy zní dál).
- **Zařízení v okolí (skupinový režim):** připojení k telefonům přátel ve vaší skupině. Aplikace o ně žádá jen při vytvoření skupiny nebo připojení k ní. Nic se nehledá ani neinzeruje, dokud neprobíhá společná vycházka; polohu můžete kdykoli skrýt nebo skupinu opustit. Pokud sdílíte jen polohu bez spuštěného měření, zobrazuje se oznámení s tlačítkem Zastavit, dokud GPS běží pro skupinu. Přátelé si ponechají, co jste jim už nasdíleli.
- **Oznámení a služby na popředí (připojené zařízení, poloha, mikrofon):** trvalé oznámení o měření a upozornění na alarm a udržení měření při vypnuté obrazovce.
- **Internet, stav sítě a Wi-Fi, přístup k místní síti:** spojení z oddílu 3, detektory v síti LAN a tiskárny štítků na Wi-Fi. Od Androidu 17 vyžaduje spojení s ručně zadanou tiskárnou přístup k *místní síti* (součást Zařízení v okolí); hledání tiskáren přes systémový výběr jej nevyžaduje.
- **Zařízení v okolí / Bluetooth (tiskárna):** výpis vašich spárovaných Bluetooth tiskáren a tisk na nich. Na pozadí se nic nehledá; tiskárny na Wi-Fi se hledají jen po dobu, co máte otevřený list *Najít na Wi-Fi*.
- **Přítomnost spárovaného zařízení, vibrace, zámek probuzení, výjimka z optimalizace baterie:** spolehlivé spojení s detektorem a alarmy na pozadí a upozornění pomocí vibrací.
- **Fotoaparát a fotografie:** oprávnění k fotoaparátu slouží k jedinému účelu, **skeneru QR štítků** (naskenování štítku na vzorku horniny otevře příslušný nález). Živý obraz se analyzuje jen v paměti telefonu; žádný snímek ani video se nikdy nenahrává, neukládá ani neodesílá. Aplikace o oprávnění požádá při prvním skenování a také před akcí *Vyfotit* u nálezu, protože to Android u aplikací, které ho deklarují, vyžaduje (samotnou fotografii pořizuje vaše aplikace fotoaparátu). Výběr fotografie používá systémový výběr fotografií; do aplikace se zkopíruje jen snímek, který vyberete. Vytištěný QR štítek obsahuje jen náhodné ID nálezu, nikdy polohu, název, naměřenou hodnotu ani osobní údaje.
- **Aplikace pro hodinky:** vibrace, zámek probuzení, oznámení a celoobrazovkové upozornění, aby se alarmy k vám dostaly.

## 5. Děti

FieldTick není určen dětem a vědomě neshromažďuje údaje od nikoho, ani od dětí.

## 6. Uchovávání a mazání údajů

Vaše údaje jsou pouze ve vašem zařízení. Jednotlivé záznamy, nálezy, spektra, fotografie a hlasové poznámky můžete smazat v aplikaci, nebo smazat vše vymazáním úložiště aplikace v nastavení Androidu či odinstalací aplikace. Data přátel ze skupiny (jejich trasy, nálezy, fotografie a pokrytá plocha) zůstanou po odchodu ze skupiny nebo jejím ukončení v telefonu jen pro čtení v části *Dřívější skupiny*, dokud nezvolíte *Smazat data přátel* (zeptáme se vás při odchodu). Soubory, které jste exportovali nebo sdíleli jinam, je třeba smazat tam, kam jste je uložili. Protože vývojář nic nepřijímá, nemá na svém serveru co mazat.

## 7. Zabezpečení

Data jsou uložena v soukromém úložišti aplikace. Hesla k MQTT a podobná tajemství jsou šifrována klíčem uloženým v systému Android Keystore. Spojení s mapami a komunitními službami používají HTTPS; MQTT používá TLS, pokud jej zapnete. Detektory v síti LAN a nešifrované MQTT jsou stejně soukromé jako síť, kterou používají.

## 8. Změny

Pokud se tyto zásady změní, nová verze bude zveřejněna s novým datem účinnosti v repozitáři projektu a dodána s aplikací. Podstatné změny budou uvedeny také v poznámkách k vydání.

## 9. Kontakt

S dotazy a žádostmi se prosím obraťte na nás otevřením issue v repozitáři FieldTick na GitHubu (github.com/mich41v4294/fieldtick) nebo na kontaktní e-mail vývojáře uvedený na stránce aplikace FieldTick v Google Play.
