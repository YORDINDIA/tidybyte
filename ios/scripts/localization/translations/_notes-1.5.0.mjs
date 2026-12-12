#!/usr/bin/env node
/**
 * Release notes for 1.5.0, in all 37 storefront locales.
 *
 * 1.5.0 replaces the external Buy Me a Coffee link with three optional
 * consumable in-app tips (tip.small, tip.medium, tip.large) in Settings.
 * Tips unlock nothing; every feature stays free.
 *
 * "TidyByte" and "Buy Me a Coffee" stay Latin.
 *
 * App Store Connect allows 4000 characters; every value below is far under.
 *
 * Machine-drafted, like the rest of the store copy: not a native review pass.
 *
 * Run from ios/: node scripts/localization/translations/_notes-1.5.0.mjs
 */

import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const LISTINGS = join(ROOT, 'docs', 'appstore', 'listings.json');
const LIMIT = 4000;

const NOTES = {
  en: "Buy Me a Coffee is now built in. If TidyByte saves you space, you can leave a small, medium, or large coffee from Settings. Tips are optional and unlock nothing: every feature stays free. Everything still runs on your device: no account, no ads, no subscription.",
  hi: "Buy Me a Coffee अब ऐप में ही है। अगर TidyByte आपकी जगह बचाता है, तो आप सेटिंग्स से छोटी, मीडियम या बड़ी कॉफ़ी दे सकते हैं। टिप वैकल्पिक हैं और कुछ भी अनलॉक नहीं करतीं: हर फ़ीचर मुफ़्त रहता है। सब कुछ अब भी आपके डिवाइस पर ही चलता है: कोई अकाउंट नहीं, कोई विज्ञापन नहीं, कोई सब्सक्रिप्शन नहीं।",
  bn: "Buy Me a Coffee এখন অ্যাপেই আছে। TidyByte আপনার জায়গা বাঁচালে সেটিংস থেকে ছোট, মাঝারি বা বড় কফি দিতে পারেন। টিপ ঐচ্ছিক এবং কিছুই আনলক করে না: প্রতিটি ফিচার ফ্রি থাকে। সবকিছু আগের মতোই আপনার ডিভাইসেই চলে: কোনো অ্যাকাউন্ট নেই, বিজ্ঞাপন নেই, সাবস্ক্রিপশন নেই।",
  ta: "Buy Me a Coffee இப்போது பயன்பாட்டிலேயே உள்ளது. TidyByte உங்கள் இடத்தைச் சேமித்தால், அமைப்புகளிலிருந்து சிறிய, நடுத்தர அல்லது பெரிய காபி கொடுக்கலாம். டிப்ஸ் விருப்பமானவை, எதையும் திறப்பதில்லை: ஒவ்வொரு அம்சமும் இலவசமாகவே இருக்கும். எல்லாமே இன்னும் உங்கள் சாதனத்திலேயே இயங்குகிறது: கணக்கு இல்லை, விளம்பரம் இல்லை, சந்தா இல்லை.",
  te: "Buy Me a Coffee ఇప్పుడు యాప్‌లోనే ఉంది. TidyByte మీకు స్థలం ఆదా చేస్తే, సెట్టింగ్‌ల నుండి చిన్న, మీడియం లేదా పెద్ద కాఫీ ఇవ్వవచ్చు. టిప్‌లు ఐచ్ఛికం, ఏదీ అన్‌లాక్ చేయవు: ప్రతి ఫీచర్ ఉచితంగానే ఉంటుంది. అన్నీ ఇప్పటికీ మీ పరికరంలోనే నడుస్తాయి: ఖాతా లేదు, ప్రకటనలు లేవు, సబ్‌స్క్రిప్షన్ లేదు.",
  mr: "Buy Me a Coffee आता अॅपमध्येच आहे. TidyByte तुमची जागा वाचवत असल्यास, सेटिंग्जमधून लहान, मध्यम किंवा मोठी कॉफी देऊ शकता. टिप्स ऐच्छिक आहेत आणि काहीही अनलॉक करत नाहीत: प्रत्येक सुविधा मोफत राहते. सगळे काही अजूनही तुमच्या डिव्हाइसवरच चालते: खाते नाही, जाहिराती नाहीत, सबस्क्रिप्शन नाही.",
  gu: "Buy Me a Coffee હવે એપમાં જ છે. TidyByte તમારી જગ્યા બચાવે તો, સેટિંગ્સમાંથી નાની, મધ્યમ કે મોટી કૉફી આપી શકો છો. ટિપ્સ વૈકલ્પિક છે અને કંઈ અનલૉક કરતી નથી: દરેક સુવિધા મફત રહે છે. બધું હજુ પણ તમારા ડિવાઇસ પર જ ચાલે છે: કોઈ એકાઉન્ટ નહીં, કોઈ જાહેરાત નહીં, કોઈ સબ્સ્ક્રિપ્શન નહીં.",
  kn: "Buy Me a Coffee ಈಗ ಆ್ಯಪ್‌ನಲ್ಲೇ ಇದೆ. TidyByte ನಿಮ್ಮ ಜಾಗ ಉಳಿಸಿದರೆ, ಸೆಟ್ಟಿಂಗ್‌ಗಳಿಂದ ಸಣ್ಣ, ಮಧ್ಯಮ ಅಥವಾ ದೊಡ್ಡ ಕಾಫಿ ಕೊಡಬಹುದು. ಟಿಪ್‌ಗಳು ಐಚ್ಛಿಕ, ಏನನ್ನೂ ಅನ್‌ಲಾಕ್ ಮಾಡುವುದಿಲ್ಲ: ಪ್ರತಿ ವೈಶಿಷ್ಟ್ಯವೂ ಉಚಿತವಾಗಿಯೇ ಇರುತ್ತದೆ. ಎಲ್ಲವೂ ಈಗಲೂ ನಿಮ್ಮ ಸಾಧನದಲ್ಲೇ ನಡೆಯುತ್ತದೆ: ಖಾತೆ ಇಲ್ಲ, ಜಾಹೀರಾತು ಇಲ್ಲ, ಚಂದಾದಾರಿಕೆ ಇಲ್ಲ.",
  ml: "Buy Me a Coffee ഇപ്പോൾ ആപ്പിൽ തന്നെയുണ്ട്. TidyByte നിങ്ങൾക്ക് സ്ഥലം ലാഭിക്കുന്നുവെങ്കിൽ, ക്രമീകരണങ്ങളിൽ നിന്ന് ചെറിയ, ഇടത്തരം അല്ലെങ്കിൽ വലിയ കോഫി നൽകാം. ടിപ്പുകൾ ഐച്ഛികമാണ്, ഒന്നും അൺലോക്ക് ചെയ്യുന്നില്ല: എല്ലാ സവിശേഷതകളും സൗജന്യമായി തുടരും. എല്ലാം ഇപ്പോഴും നിങ്ങളുടെ ഉപകരണത്തിൽ തന്നെ പ്രവർത്തിക്കുന്നു: അക്കൗണ്ടില്ല, പരസ്യങ്ങളില്ല, സബ്സ്ക്രിപ്ഷനില്ല.",
  pa: "Buy Me a Coffee ਹੁਣ ਐਪ ਵਿੱਚ ਹੀ ਹੈ। ਜੇ TidyByte ਤੁਹਾਡੀ ਥਾਂ ਬਚਾਉਂਦਾ ਹੈ, ਤਾਂ ਤੁਸੀਂ ਸੈਟਿੰਗਾਂ ਤੋਂ ਛੋਟੀ, ਦਰਮਿਆਨੀ ਜਾਂ ਵੱਡੀ ਕੌਫ਼ੀ ਦੇ ਸਕਦੇ ਹੋ। ਟਿੱਪ ਵਿਕਲਪਿਕ ਹਨ ਅਤੇ ਕੁਝ ਵੀ ਅਨਲੌਕ ਨਹੀਂ ਕਰਦੇ: ਹਰ ਸੁਵਿਧਾ ਮੁਫ਼ਤ ਰਹਿੰਦੀ ਹੈ। ਸਭ ਕੁਝ ਅਜੇ ਵੀ ਤੁਹਾਡੇ ਡਿਵਾਈਸ 'ਤੇ ਹੀ ਚੱਲਦਾ ਹੈ: ਕੋਈ ਖਾਤਾ ਨਹੀਂ, ਕੋਈ ਇਸ਼ਤਿਹਾਰ ਨਹੀਂ, ਕੋਈ ਸਬਕ੍ਰਿਪਸ਼ਨ ਨਹੀਂ।",
  es: "Buy Me a Coffee ya está dentro de la app. Si TidyByte te ahorra espacio, puedes invitar a un café pequeño, mediano o grande desde Ajustes. Las propinas son opcionales y no desbloquean nada: todas las funciones siguen siendo gratis. Todo sigue funcionando en tu dispositivo: sin cuenta, sin anuncios, sin suscripción.",
  'es-MX': "Buy Me a Coffee ya está dentro de la app. Si TidyByte te ahorra espacio, puedes invitar un café chico, mediano o grande desde Configuración. Las propinas son opcionales y no desbloquean nada: todas las funciones siguen siendo gratis. Todo sigue funcionando en tu dispositivo: sin cuenta, sin anuncios, sin suscripción.",
  fr: "Buy Me a Coffee est désormais intégré. Si TidyByte vous fait gagner de la place, vous pouvez offrir un petit, moyen ou grand café depuis les Réglages. Les pourboires sont facultatifs et ne débloquent rien : toutes les fonctions restent gratuites. Tout fonctionne toujours sur votre appareil : pas de compte, pas de pub, pas d’abonnement.",
  de: "Buy Me a Coffee ist jetzt in die App integriert. Wenn TidyByte dir Speicher spart, kannst du in den Einstellungen einen kleinen, mittleren oder großen Kaffee ausgeben. Trinkgeld ist freiwillig und schaltet nichts frei: Jede Funktion bleibt kostenlos. Alles läuft weiterhin auf deinem Gerät: kein Konto, keine Werbung, kein Abo.",
  'pt-BR': "O Buy Me a Coffee agora está dentro do app. Se o TidyByte libera espaço para você, dá para oferecer um café pequeno, médio ou grande nos Ajustes. As gorjetas são opcionais e não desbloqueiam nada: todos os recursos continuam grátis. Tudo continua rodando no seu aparelho: sem conta, sem anúncios, sem assinatura.",
  it: "Buy Me a Coffee ora è integrato nell’app. Se TidyByte ti fa risparmiare spazio, puoi offrire un caffè piccolo, medio o grande dalle Impostazioni. Le mance sono facoltative e non sbloccano nulla: tutte le funzioni restano gratis. Tutto funziona ancora sul tuo dispositivo: niente account, niente pubblicità, niente abbonamento.",
  ja: "Buy Me a Coffee がアプリに組み込まれました。TidyByte で容量が空いたら、設定からコーヒー（S・M・L）をおごれます。チップは任意で、何も解放しません。すべての機能は引き続き無料です。すべてこれまでどおりデバイス上で動作します。アカウント、広告、サブスクリプションはありません。",
  ko: "이제 앱에서 바로 Buy Me a Coffee를 이용할 수 있습니다. TidyByte로 공간을 확보했다면 설정에서 작은, 중간, 큰 커피를 보낼 수 있습니다. 팁은 선택 사항이며 아무것도 잠금 해제하지 않습니다. 모든 기능은 계속 무료입니다. 모든 작업은 여전히 기기에서 실행됩니다. 계정, 광고, 구독이 없습니다.",
  'zh-Hans': "Buy Me a Coffee 现已内置于应用中。如果 TidyByte 帮你省下了空间，可以在“设置”中请一杯小杯、中杯或大杯咖啡。打赏完全自愿，不会解锁任何内容：所有功能依然免费。一切仍在你的设备上运行：无需账户，没有广告，没有订阅。",
  'zh-Hant': "Buy Me a Coffee 現已內建於 App 中。如果 TidyByte 幫你省下了空間，可以在「設定」中請一杯小杯、中杯或大杯咖啡。打賞完全自願，不會解鎖任何內容：所有功能依然免費。一切仍在你的裝置上執行：不需帳號，沒有廣告，沒有訂閱。",
  ru: "Buy Me a Coffee теперь встроен в приложение. Если TidyByte освобождает вам место, в Настройках можно угостить маленьким, средним или большим кофе. Чаевые необязательны и ничего не открывают: все функции остаются бесплатными. Всё по-прежнему работает на вашем устройстве: без аккаунта, без рекламы, без подписки.",
  ar: "أصبح Buy Me a Coffee مدمجًا في التطبيق. إذا وفّر لك TidyByte مساحة، يمكنك تقديم قهوة صغيرة أو متوسطة أو كبيرة من الإعدادات. الإكراميات اختيارية ولا تفتح أي شيء: تبقى كل الميزات مجانية. لا يزال كل شيء يعمل على جهازك: بلا حساب، بلا إعلانات، بلا اشتراك.",
  he: "Buy Me a Coffee מובנה עכשיו באפליקציה. אם TidyByte חוסכת לכם מקום, אפשר לקנות קפה קטן, בינוני או גדול מההגדרות. הטיפים אופציונליים ולא פותחים שום דבר: כל התכונות נשארות חינמיות. הכול עדיין רץ במכשיר שלכם: בלי חשבון, בלי פרסומות, בלי מנוי.",
  id: "Buy Me a Coffee kini ada di dalam aplikasi. Jika TidyByte menghemat ruang Anda, Anda bisa memberi kopi kecil, sedang, atau besar dari Pengaturan. Tip bersifat opsional dan tidak membuka apa pun: semua fitur tetap gratis. Semuanya tetap berjalan di perangkat Anda: tanpa akun, tanpa iklan, tanpa langganan.",
  vi: "Buy Me a Coffee giờ đã có ngay trong ứng dụng. Nếu TidyByte giúp bạn tiết kiệm dung lượng, bạn có thể tặng một ly cà phê nhỏ, vừa hoặc lớn trong Cài đặt. Tiền tip là tùy chọn và không mở khóa gì: mọi tính năng vẫn miễn phí. Mọi thứ vẫn chạy trên thiết bị của bạn: không tài khoản, không quảng cáo, không đăng ký.",
  th: "ตอนนี้ Buy Me a Coffee อยู่ในแอปแล้ว หาก TidyByte ช่วยประหยัดพื้นที่ให้คุณ คุณสามารถเลี้ยงกาแฟแก้วเล็ก กลาง หรือใหญ่ได้จากการตั้งค่า ทิปเป็นทางเลือกและไม่ปลดล็อกสิ่งใด ทุกฟีเจอร์ยังคงใช้ฟรี ทุกอย่างยังทำงานบนอุปกรณ์ของคุณ ไม่มีบัญชี ไม่มีโฆษณา ไม่มีการสมัครสมาชิก",
  tr: "Buy Me a Coffee artık uygulamanın içinde. TidyByte size yer kazandırıyorsa Ayarlar’dan küçük, orta veya büyük bir kahve ısmarlayabilirsiniz. Bahşiş isteğe bağlıdır ve hiçbir şeyin kilidini açmaz: tüm özellikler ücretsiz kalır. Her şey yine cihazınızda çalışır: hesap yok, reklam yok, abonelik yok.",
  pl: "Buy Me a Coffee jest teraz w aplikacji. Jeśli TidyByte oszczędza Ci miejsce, możesz postawić małą, średnią lub dużą kawę w Ustawieniach. Napiwki są dobrowolne i niczego nie odblokowują: wszystkie funkcje pozostają bezpłatne. Wszystko nadal działa na Twoim urządzeniu: bez konta, bez reklam, bez subskrypcji.",
  nl: "Buy Me a Coffee zit nu in de app. Bespaart TidyByte je ruimte, dan kun je via Instellingen een kleine, middelgrote of grote koffie geven. Fooien zijn optioneel en ontgrendelen niets: alle functies blijven gratis. Alles draait nog steeds op je toestel: geen account, geen advertenties, geen abonnement.",
  uk: "Buy Me a Coffee тепер вбудовано в застосунок. Якщо TidyByte звільняє вам місце, у Параметрах можна пригостити маленькою, середньою або великою кавою. Чайові необов’язкові й нічого не відкривають: усі функції залишаються безкоштовними. Усе й надалі працює на вашому пристрої: без облікового запису, без реклами, без підписки.",
  ms: "Buy Me a Coffee kini terbina dalam apl. Jika TidyByte menjimatkan ruang anda, anda boleh belanja kopi kecil, sederhana atau besar daripada Tetapan. Tip adalah pilihan dan tidak membuka apa-apa: semua ciri kekal percuma. Semuanya masih berjalan pada peranti anda: tiada akaun, tiada iklan, tiada langganan.",
  ro: "Buy Me a Coffee este acum în aplicație. Dacă TidyByte îți eliberează spațiu, poți oferi o cafea mică, medie sau mare din Configurări. Bacșișurile sunt opționale și nu deblochează nimic: toate funcțiile rămân gratuite. Totul rulează în continuare pe dispozitivul tău: fără cont, fără reclame, fără abonament.",
  cs: "Buy Me a Coffee je teď přímo v aplikaci. Pokud vám TidyByte šetří místo, můžete v Nastavení koupit malou, střední nebo velkou kávu. Spropitné je dobrovolné a nic neodemyká: všechny funkce zůstávají zdarma. Vše dál běží ve vašem zařízení: bez účtu, bez reklam, bez předplatného.",
  el: "Το Buy Me a Coffee είναι πλέον μέσα στην εφαρμογή. Αν το TidyByte σού εξοικονομεί χώρο, μπορείς να κεράσεις έναν μικρό, μεσαίο ή μεγάλο καφέ από τις Ρυθμίσεις. Τα φιλοδωρήματα είναι προαιρετικά και δεν ξεκλειδώνουν τίποτα: όλες οι λειτουργίες μένουν δωρεάν. Όλα εξακολουθούν να εκτελούνται στη συσκευή σου: χωρίς λογαριασμό, χωρίς διαφημίσεις, χωρίς συνδρομή.",
  sv: "Buy Me a Coffee finns nu i appen. Om TidyByte sparar utrymme åt dig kan du bjuda på en liten, mellanstor eller stor kaffe i Inställningar. Dricks är frivillig och låser inte upp något: alla funktioner förblir gratis. Allt körs fortfarande på din enhet: inget konto, ingen reklam, ingen prenumeration.",
  ur: "Buy Me a Coffee اب ایپ میں ہی موجود ہے۔ اگر TidyByte آپ کی جگہ بچاتا ہے تو آپ سیٹنگز سے چھوٹی، درمیانی یا بڑی کافی دے سکتے ہیں۔ ٹپس اختیاری ہیں اور کچھ بھی ان لاک نہیں کرتیں: ہر فیچر مفت رہتا ہے۔ سب کچھ اب بھی آپ کے ڈیوائس پر ہی چلتا ہے: کوئی اکاؤنٹ نہیں، کوئی اشتہار نہیں، کوئی سبسکرپشن نہیں۔",
  or: "Buy Me a Coffee ଏବେ ଆପ୍ ଭିତରେ ଅଛି। TidyByte ଆପଣଙ୍କ ସ୍ଥାନ ବଞ୍ଚାଇଲେ, ସେଟିଂସରୁ ଛୋଟ, ମଧ୍ୟମ କିମ୍ବା ବଡ଼ କଫି ଦେଇପାରିବେ। ଟିପ୍ସ ଇଚ୍ଛାଧୀନ ଏବଂ କିଛି ଅନଲକ୍ କରେ ନାହିଁ: ପ୍ରତ୍ୟେକ ସୁବିଧା ମାଗଣା ରହେ। ସବୁକିଛି ଏବେ ବି ଆପଣଙ୍କ ଡିଭାଇସ୍‌ରେ ଚାଲେ: ଆକାଉଣ୍ଟ ନାହିଁ, ବିଜ୍ଞାପନ ନାହିଁ, ସବସ୍କ୍ରିପସନ୍ ନାହିଁ।",
};

const listings = JSON.parse(readFileSync(LISTINGS, 'utf8'));
const languages = Object.keys(listings).filter((key) => !key.startsWith('_'));

// Measure everything before writing, so an over-length value cannot land.
let bad = 0;
for (const language of languages) {
  const value = NOTES[language];
  if (value === undefined) {
    console.error(`FAIL: no release notes for ${language}`);
    bad += 1;
    continue;
  }
  const length = [...value].length;
  if (length > LIMIT) {
    console.error(`FAIL: ${language} is ${length} chars, limit is ${LIMIT}`);
    bad += 1;
  }
}
if (bad > 0) {
  console.error(`\n${bad} problem(s). Nothing written.`);
  process.exit(1);
}

for (const language of languages) {
  const before = listings[language].whatsNew;
  listings[language].whatsNew = NOTES[language];
  const length = [...NOTES[language]].length;
  const changed = before === NOTES[language] ? '  (unchanged)' : '';
  console.log(`${language.padEnd(9)} ${String(length).padStart(4)}/${LIMIT}${changed}`);
}

writeFileSync(LISTINGS, `${JSON.stringify(listings, null, 2)}\n`);
console.log(`\n${languages.length} release note(s) written.`);
