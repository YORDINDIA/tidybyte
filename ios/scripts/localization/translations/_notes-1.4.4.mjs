#!/usr/bin/env node
/**
 * Release notes for 1.4.4, in all 37 storefront locales.
 *
 * 1.4.4 keeps scans working on very large libraries: Duplicates, Similar
 * Photos, Blurry Photos, Smart Categories and Text Photos resume after the
 * screen is left, a photo is edited, or the app is relaunched, and screens
 * stay responsive while a scan runs (#69, #70, #73). It adds the 15 languages
 * from #74 to the storefront copy and fixes swipe arrow keys and edited-photo
 * thumbnails (#83).
 *
 * Tool names are the app's own translations. The closing sentence is the
 * 1.4.0 one in every language that already had it. "TidyByte" stays Latin.
 *
 * App Store Connect allows 4000 characters; every value below is far under.
 *
 * Machine-drafted, like the rest of the store copy: not a native review pass.
 *
 * Run from ios/: node scripts/localization/translations/_notes-1.4.4.mjs
 */

import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const LISTINGS = join(ROOT, 'docs', 'appstore', 'listings.json');
const LIMIT = 4000;

const NOTES = {
  en: "Scans now keep working on very large photo libraries. Duplicates, Similar Photos, Blurry Photos, Smart Categories, and Text Photos resume where they left off after you leave the screen, edit photos, or relaunch the app, and every screen stays responsive while a scan runs. TidyByte now speaks 15 more languages, and swipe arrow keys and edited-photo thumbnails are fixed. Everything still runs on your device: no account, no ads, no subscription.",
  hi: "बहुत बड़ी फ़ोटो लाइब्रेरी पर भी स्कैन अब चलता रहता है। Duplicates, Similar Photos, Blurry Photos, Smart Categories और Text Photos स्क्रीन छोड़ने, फ़ोटो बदलने या ऐप दोबारा खोलने के बाद वहीं से शुरू होते हैं, और स्कैन के दौरान हर स्क्रीन प्रतिक्रियाशील रहती है। TidyByte अब 15 और भाषाओं में उपलब्ध है, और स्वाइप ऐरो की व संपादित फ़ोटो के थंबनेल ठीक कर दिए गए हैं। सब कुछ अब भी आपके डिवाइस पर ही चलता है: कोई अकाउंट नहीं, कोई विज्ञापन नहीं, कोई सब्सक्रिप्शन नहीं।",
  bn: "খুব বড় ফটো লাইব্রেরিতেও স্ক্যান এখন চলতে থাকে। Duplicates, Similar Photos, Blurry Photos, Smart Categories এবং Text Photos স্ক্রিন ছেড়ে গেলে, ফটো সম্পাদনা করলে বা অ্যাপ আবার খুললে যেখানে থেমেছিল সেখান থেকে শুরু হয়, এবং স্ক্যান চলাকালীন প্রতিটি স্ক্রিন সাড়া দেয়। TidyByte এখন আরও ১৫টি ভাষায় কথা বলে, এবং সোয়াইপ অ্যারো কী ও সম্পাদিত ফটোর থাম্বনেল ঠিক করা হয়েছে। সবকিছু আগের মতোই আপনার ডিভাইসেই চলে: কোনো অ্যাকাউন্ট নেই, বিজ্ঞাপন নেই, সাবস্ক্রিপশন নেই।",
  ta: "மிகப் பெரிய புகைப்பட நூலகங்களிலும் ஸ்கேன்கள் இப்போது தொடர்ந்து செயல்படும். நீங்கள் திரையை விட்டு வெளியேறிய பின், புகைப்படங்களைத் திருத்திய பின் அல்லது பயன்பாட்டை மீண்டும் திறந்த பின், Duplicates, Similar Photos, Blurry Photos, Smart Categories மற்றும் Text Photos விட்ட இடத்திலிருந்து தொடரும், மேலும் ஸ்கேன் இயங்கும்போதும் ஒவ்வொரு திரையும் பதிலளிக்கும். TidyByte இப்போது மேலும் 15 மொழிகளில் பேசுகிறது, மேலும் ஸ்வைப் அம்பு விசைகள் மற்றும் திருத்தப்பட்ட புகைப்பட சிறுபடங்கள் சரி செய்யப்பட்டன. எல்லாமே இன்னும் உங்கள் சாதனத்திலேயே இயங்குகிறது: கணக்கு இல்லை, விளம்பரம் இல்லை, சந்தா இல்லை.",
  te: "చాలా పెద్ద ఫోటో లైబ్రరీలలో కూడా స్కాన్లు ఇప్పుడు పని చేస్తాయి. మీరు స్క్రీన్ నుండి బయటకు వెళ్లినా, ఫోటోలను సవరించినా లేదా యాప్‌ను మళ్లీ తెరిచినా Duplicates, Similar Photos, Blurry Photos, Smart Categories మరియు Text Photos ఆగిన చోట నుండి కొనసాగుతాయి, మరియు స్కాన్ నడుస్తున్నప్పుడు ప్రతి స్క్రీన్ స్పందిస్తూనే ఉంటుంది. TidyByte ఇప్పుడు మరో 15 భాషల్లో మాట్లాడుతుంది, మరియు స్వైప్ బాణం కీలు, సవరించిన ఫోటో థంబ్‌నెయిల్‌లు సరిచేయబడ్డాయి. అన్నీ ఇప్పటికీ మీ పరికరంలోనే నడుస్తాయి: ఖాతా లేదు, ప్రకటనలు లేవు, సబ్‌స్క్రిప్షన్ లేదు.",
  mr: "मोठ्या फ़ोटो लायब्ररीवरही स्कॅन आता चालू राहतात. तुम्ही स्क्रीनवरून बाहेर पडल्यानंतर, फ़ोटो संपादित केल्यानंतर किंवा अॅप पुन्हा उघडल्यानंतर Duplicates, Similar Photos, Blurry Photos, Smart Categories आणि Text Photos जिथे थांबले तिथून पुढे सुरू होतात, आणि स्कॅन चालू असताना प्रत्येक स्क्रीन प्रतिसाद देत राहते. TidyByte आता आणखी 15 भाषांमध्ये बोलते, आणि स्वाइप बाण की व संपादित फ़ोटोचे थंबनेल दुरुस्त केले आहेत. सगळे काही अजूनही तुमच्या डिव्हाइसवरच चालते: खाते नाही, जाहिराती नाहीत, सबस्क्रिप्शन नाही.",
  gu: "ખૂબ મોટી ફોટો લાઇબ્રેરીમાં પણ સ્કેન હવે ચાલુ રહે છે. તમે સ્ક્રીન છોડ્યા પછી, ફોટા સંપાદિત કર્યા પછી કે એપ ફરી ખોલ્યા પછી Duplicates, Similar Photos, Blurry Photos, Smart Categories અને Text Photos જ્યાં અટક્યા હતા ત્યાંથી આગળ વધે છે, અને સ્કેન ચાલતી વખતે દરેક સ્ક્રીન પ્રતિભાવ આપતી રહે છે. TidyByte હવે વધુ 15 ભાષાઓમાં બોલે છે, અને સ્વાઇપ ઍરો કી અને સંપાદિત ફોટાના થંબનેલ સુધારવામાં આવ્યા છે. બધું હજુ પણ તમારા ડિવાઇસ પર જ ચાલે છે: કોઈ એકાઉન્ટ નહીં, કોઈ જાહેરાત નહીં, કોઈ સબ્સ્ક્રિપ્શન નહીં.",
  kn: "ಬಹಳ ದೊಡ್ಡ ಫೋಟೋ ಲೈಬ್ರರಿಗಳಲ್ಲಿಯೂ ಸ್ಕ್ಯಾನ್‌ಗಳು ಈಗ ಕೆಲಸ ಮಾಡುತ್ತವೆ. ನೀವು ಪರದೆಯಿಂದ ಹೊರಬಂದ ನಂತರ, ಫೋಟೋಗಳನ್ನು ಸಂಪಾದಿಸಿದ ನಂತರ ಅಥವಾ ಆ್ಯಪ್‌ನ್ನು ಮತ್ತೆ ತೆರೆದ ನಂತರ Duplicates, Similar Photos, Blurry Photos, Smart Categories ಮತ್ತು Text Photos ನಿಂತ ಕಡೆಯಿಂದ ಮುಂದುವರಿಯುತ್ತವೆ, ಮತ್ತು ಸ್ಕ್ಯಾನ್ ನಡೆಯುವಾಗ ಪ್ರತಿಯೊಂದು ಪರದೆಯೂ ಸ್ಪಂದಿಸುತ್ತಿರುತ್ತದೆ. TidyByte ಈಗ ಮತ್ತೆ 15 ಭಾಷೆಗಳಲ್ಲಿ ಮಾತನಾಡುತ್ತದೆ, ಮತ್ತು ಸ್ವೈಪ್ ಬಾಣ ಕೀಗಳು ಹಾಗೂ ಸಂಪಾದಿಸಿದ ಫೋಟೋ ಥಂಬ್‌ನೇಲ್‌ಗಳನ್ನು ಸರಿಪಡಿಸಲಾಗಿದೆ. ಎಲ್ಲವೂ ಈಗಲೂ ನಿಮ್ಮ ಸಾಧನದಲ್ಲೇ ನಡೆಯುತ್ತದೆ: ಖಾತೆ ಇಲ್ಲ, ಜಾಹೀರಾತು ಇಲ್ಲ, ಚಂದಾದಾರಿಕೆ ಇಲ್ಲ.",
  ml: "വളരെ വലിയ ഫോട്ടോ ലൈബ്രറികളിലും സ്കാനുകൾ ഇപ്പോൾ പ്രവർത്തിക്കും. നിങ്ങൾ സ്ക്രീനിൽ നിന്ന് പുറത്തുപോയ ശേഷം, ഫോട്ടോകൾ എഡിറ്റ് ചെയ്ത ശേഷം അല്ലെങ്കിൽ ആപ്പ് വീണ്ടും തുറന്ന ശേഷം Duplicates, Similar Photos, Blurry Photos, Smart Categories, Text Photos എന്നിവ അവസാനിച്ച സ്ഥലത്ത് നിന്ന് തുടരും, സ്കാൻ പ്രവർത്തിക്കുമ്പോഴും ഓരോ സ്ക്രീനും പ്രതികരിക്കും. TidyByte ഇപ്പോൾ 15 ഭാഷകളിൽ കൂടി സംസാരിക്കുന്നു, സ്വൈപ്പ് അമ്പടയാള കീകളും എഡിറ്റ് ചെയ്ത ഫോട്ടോകളുടെ തമ്പ്‌നെയിലുകളും പരിഹരിച്ചിരിക്കുന്നു. എല്ലാം ഇപ്പോഴും നിങ്ങളുടെ ഉപകരണത്തിൽ തന്നെ പ്രവർത്തിക്കുന്നു: അക്കൗണ്ടില്ല, പരസ്യങ്ങളില്ല, സബ്സ്ക്രിപ്ഷനില്ല.",
  pa: "ਬਹੁਤ ਵੱਡੀਆਂ ਫੋਟੋ ਲਾਇਬ੍ਰੇਰੀਆਂ ਵਿਚ ਵੀ ਸਕੈਨ ਹੁਣ ਚਲਦੇ ਰਹਿੰਦੇ ਹਨ। ਸਕ੍ਰੀਨ ਛੱਡਣ, ਫੋਟੋ ਸੰਪਾਦਿਤ ਕਰਨ ਜਾਂ ਐਪ ਮੁੜ ਖੋਲ੍ਹਣ ਤੋਂ ਬਾਅਦ Duplicates, Similar Photos, Blurry Photos, Smart Categories ਅਤੇ Text Photos ਉੱਥੋਂ ਹੀ ਅੱਗੇ ਵਧਦੇ ਹਨ ਜਿੱਥੇ ਰੁਕੇ ਸਨ, ਅਤੇ ਸਕੈਨ ਦੌਰਾਨ ਹਰ ਸਕ੍ਰੀਨ ਜਵਾਬ ਦਿੰਦੀ ਰਹਿੰਦੀ ਹੈ। TidyByte ਹੁਣ 15 ਹੋਰ ਭਾਸ਼ਾਵਾਂ ਵਿਚ ਬੋਲਦਾ ਹੈ, ਅਤੇ ਸਵਾਈਪ ਤੀਰ ਕੁੰਜੀਆਂ ਤੇ ਸੰਪਾਦਿਤ ਫੋਟੋਆਂ ਦੇ ਥੰਬਨੇਲ ਠੀਕ ਕਰ ਦਿੱਤੇ ਗਏ ਹਨ। ਸਭ ਕੁਝ ਅਜੇ ਵੀ ਤੁਹਾਡੇ ਡਿਵਾਈਸ 'ਤੇ ਹੀ ਚੱਲਦਾ ਹੈ: ਕੋਈ ਖਾਤਾ ਨਹੀਂ, ਕੋਈ ਇਸ਼ਤਿਹਾਰ ਨਹੀਂ, ਕੋਈ ਸਬਕ੍ਰਿਪਸ਼ਨ ਨਹੀਂ।",
  es: "Los análisis ahora siguen funcionando en bibliotecas de fotos muy grandes. Duplicates, Similar Photos, Blurry Photos, Smart Categories y Text Photos continúan donde quedaron cuando sales de la pantalla, editas fotos o vuelves a abrir la app, y cada pantalla responde mientras un análisis está en curso. TidyByte ahora habla 15 idiomas más, y las teclas de flecha de deslizamiento y las miniaturas de fotos editadas están corregidas. Todo sigue funcionando en tu dispositivo: sin cuenta, sin anuncios, sin suscripción.",
  'es-MX': "Los análisis ahora siguen funcionando en bibliotecas de fotos muy grandes. Duplicates, Similar Photos, Blurry Photos, Smart Categories y Text Photos continúan donde quedaron cuando sales de la pantalla, editas fotos o vuelves a abrir la app, y cada pantalla responde mientras un análisis está en curso. TidyByte ahora habla 15 idiomas más, y las teclas de flecha de deslizamiento y las miniaturas de fotos editadas están corregidas. Todo sigue funcionando en tu dispositivo: sin cuenta, sin anuncios, sin suscripción.",
  fr: "Les analyses fonctionnent désormais sur de très grandes bibliothèques de photos. Duplicates, Similar Photos, Blurry Photos, Smart Categories et Text Photos reprennent là où ils s'étaient arrêtés lorsque vous quittez l'écran, modifiez des photos ou rouvrez l'app, et chaque écran reste réactif pendant une analyse. TidyByte parle désormais 15 langues supplémentaires, et les touches fléchées du balayage ainsi que les vignettes de photos modifiées sont corrigées. Tout fonctionne toujours sur votre appareil : sans compte, sans publicité, sans abonnement.",
  de: "Analysen funktionieren jetzt auch auf sehr großen Fotobibliotheken. Duplicates, Similar Photos, Blurry Photos, Smart Categories und Text Photos setzen dort fort, wo sie aufgehört haben, wenn du den Bildschirm verlässt, Fotos bearbeitest oder die App erneut öffnest, und jeder Bildschirm bleibt während einer Analyse reaktionsfähig. TidyByte spricht jetzt 15 weitere Sprachen, und Pfeiltasten zum Wischen sowie Vorschaubilder bearbeiteter Fotos sind behoben. Alles läuft weiterhin auf deinem Gerät: kein Konto, keine Werbung, kein Abo.",
  'pt-BR': "As verificações agora funcionam em bibliotecas de fotos muito grandes. Duplicates, Similar Photos, Blurry Photos, Smart Categories e Text Photos continuam de onde pararam quando você sai da tela, edita fotos ou reabre o app, e cada tela permanece responsiva durante uma verificação. O TidyByte agora fala mais 15 idiomas, e as teclas de seta ao deslizar e as miniaturas de fotos editadas foram corrigidas. Tudo continua rodando no seu aparelho: sem conta, sem anúncios, sem assinatura.",
  it: "Le scansioni ora funzionano anche su librerie foto molto grandi. Duplicates, Similar Photos, Blurry Photos, Smart Categories e Text Photos riprendono da dove si erano fermati quando lasci lo schermo, modifichi le foto o riapri l'app, e ogni schermata resta reattiva durante una scansione. TidyByte ora parla altre 15 lingue e i tasti freccia dello scorrimento e le miniature delle foto modificate sono stati corretti. Tutto funziona ancora sul tuo dispositivo: nessun account, nessuna pubblicità, nessun abbonamento.",
  ja: "スキャンは現在、非常に大きな写真ライブラリでも動作します。画面を離れたとき、写真を編集したとき、またはアプリを再起動したとき、Duplicates、Similar Photos、Blurry Photos、Smart Categories、Text Photos は中断した場所から再開し、スキャン中もすべての画面が応答し続けます。TidyByte はさらに 15 言語に対応し、スワイプの矢印キーと編集済み写真のサムネイルも修正されました。これまでどおり、すべてデバイス上で動作します。アカウント不要、広告なし、サブスクリプションなし。",
  ko: "스캔이 이제 사진이 매우 많은 라이브러리에서도 작동합니다. 화면을 벗어나거나, 사진을 편집하거나, 앱을 다시 열어도 Duplicates, Similar Photos, Blurry Photos, Smart Categories, Text Photos는 중단된 지점부터 이어지며, 스캔 중에도 모든 화면이 계속 응답합니다. TidyByte는 이제 15개 언어를 더 지원하고, 스와이프 화살표 키와 편집된 사진의 썸네일도 수정되었습니다. 모든 작업은 여전히 기기에서만 실행됩니다. 계정, 광고, 구독이 없습니다.",
  'zh-Hans': "扫描现在可以在非常大的照片资料库中正常工作。离开屏幕、编辑照片或重新打开应用后，Duplicates、Similar Photos、Blurry Photos、Smart Categories 和 Text Photos 都会从中断处继续，扫描期间每个屏幕也保持响应。TidyByte 现在支持另外 15 种语言，滑动箭头键和已编辑照片的缩略图也已修复。一切仍在你的设备上运行：无需账户，没有广告，没有订阅。",
  'zh-Hant': "掃描現在可以在非常大的照片資料庫中運作。離開畫面、編輯照片或重新開啟應用程式後，Duplicates、Similar Photos、Blurry Photos、Smart Categories 和 Text Photos 都會從中斷處繼續，掃描期間每個畫面也保持回應。TidyByte 現在支援另外 15 種語言，滑動箭頭鍵和已編輯照片的縮圖也已修復。所有處理都在你的裝置上進行：沒有帳號，沒有廣告，沒有訂閱。",
  ru: "Сканирование теперь работает даже на очень больших фотобиблиотеках. Duplicates, Similar Photos, Blurry Photos, Smart Categories и Text Photos продолжаются с того места, где остановились, когда вы покидаете экран, редактируете фото или снова открываете приложение, а каждый экран остаётся отзывчивым во время сканирования. TidyByte теперь говорит ещё на 15 языках, а стрелки свайпа и миниатюры отредактированных фото исправлены. Всё по-прежнему работает на вашем устройстве: без аккаунта, без рекламы, без подписки.",
  ar: "تعمل عمليات المسح الآن على مكتبات صور كبيرة جداً. تستأنف Duplicates وSimilar Photos وBlurry Photos وSmart Categories وText Photos من حيث توقفت عند مغادرة الشاشة أو تعديل الصور أو إعادة فتح التطبيق، وتبقى كل شاشة مستجيبة أثناء المسح. يتحدث TidyByte الآن بـ15 لغة إضافية، وتم إصلاح مفاتيح الأسهم للسحب ومصغرات الصور المعدّلة. كل شيء ما زال يعمل على جهازك: بلا حساب، بلا إعلانات، بلا اشتراك.",
  he: "סריקות פועלות כעת גם בספריות תמונות גדולות מאוד. Duplicates, Similar Photos, Blurry Photos, Smart Categories ו-Text Photos ממשיכות מהנקודה שבה עצרו לאחר שעוזבים את המסך, עורכים תמונות או פותחים את האפליקציה מחדש, וכל מסך נשאר מגיב במהלך סריקה. TidyByte דובר כעת 15 שפות נוספות, ומקשי החצים של ההחלקה והממוזערים של תמונות שנערכו תוקנו. הכול עדיין רץ במכשיר שלך: בלי חשבון, בלי פרסומות, בלי מנוי.",
  id: "Pemindaian sekarang tetap berfungsi pada pustaka foto yang sangat besar. Duplicates, Similar Photos, Blurry Photos, Smart Categories, dan Text Photos melanjutkan dari tempat terakhir saat Anda meninggalkan layar, mengedit foto, atau membuka kembali aplikasi, dan setiap layar tetap responsif selama pemindaian berlangsung. TidyByte kini tersedia dalam 15 bahasa lagi, dan tombol panah geser serta miniatur foto yang diedit telah diperbaiki. Semua tetap berjalan di perangkat Anda: tanpa akun, tanpa iklan, tanpa langganan.",
  vi: "Việc quét giờ hoạt động trên các thư viện ảnh rất lớn. Duplicates, Similar Photos, Blurry Photos, Smart Categories và Text Photos tiếp tục từ chỗ đã dừng khi bạn rời màn hình, chỉnh sửa ảnh hoặc mở lại ứng dụng, và mọi màn hình vẫn phản hồi trong lúc quét. TidyByte giờ có thêm 15 ngôn ngữ, và các phím mũi tên vuốt cùng hình thu nhỏ của ảnh đã chỉnh sửa đã được sửa. Mọi thứ vẫn chạy trên thiết bị của bạn: không tài khoản, không quảng cáo, không đăng ký.",
  th: "การสแกนทำงานบนคลังภาพขนาดใหญ่มากได้แล้ว Duplicates, Similar Photos, Blurry Photos, Smart Categories และ Text Photos จะทำต่อจากจุดที่หยุดไว้เมื่อคุณออกจากหน้าจอ แก้ไขภาพ หรือเปิดแอปอีกครั้ง และทุกหน้าจอยังตอบสนองขณะสแกน TidyByte รองรับอีก 15 ภาษา และได้แก้ไขปุ่มลูกศรสำหรับปัดหน้าจอและภาพย่อของภาพที่แก้ไขแล้ว ทุกอย่างทำงานบนอุปกรณ์ของคุณ: ไม่มีบัญชี ไม่มีโฆษณา ไม่มีการสมัครสมาชิก",
  tr: "Taramalar artık çok büyük fotoğraf kitaplıklarında da çalışıyor. Ekrandan ayrıldıktan, fotoğrafları düzenledikten veya uygulamayı yeniden açtıktan sonra Duplicates, Similar Photos, Blurry Photos, Smart Categories ve Text Photos kaldıkları yerden devam eder ve tarama sırasında her ekran duyarlı kalır. TidyByte artık 15 dil daha konuşuyor ve kaydırma ok tuşları ile düzenlenen fotoğrafların küçük resimleri düzeltildi. Her şey hâlâ cihazınızda çalışır: hesap yok, reklam yok, abonelik yok.",
  pl: "Skanowanie działa teraz w bardzo dużych bibliotekach zdjęć. Duplicates, Similar Photos, Blurry Photos, Smart Categories i Text Photos wznawiają od miejsca zatrzymania po opuszczeniu ekranu, edycji zdjęć lub ponownym otwarciu aplikacji, a każdy ekran pozostaje responsywny podczas skanowania. TidyByte obsługuje teraz 15 kolejnych języków, a strzałki przesuwania i miniatury edytowanych zdjęć zostały naprawione. Wszystko nadal działa na Twoim urządzeniu: bez konta, bez reklam, bez subskrypcji.",
  nl: "Scans werken nu ook op zeer grote fotobibliotheken. Duplicates, Similar Photos, Blurry Photos, Smart Categories en Text Photos gaan verder waar ze waren gebleven wanneer je het scherm verlaat, foto's bewerkt of de app opnieuw opent, en elk scherm blijft reageren tijdens een scan. TidyByte spreekt nu 15 talen meer, en de pijltjestoetsen voor vegen en miniaturen van bewerkte foto's zijn hersteld. Alles draait nog steeds op je apparaat: geen account, geen advertenties, geen abonnement.",
  uk: "Сканування тепер працює у дуже великих бібліотеках фотографій. Duplicates, Similar Photos, Blurry Photos, Smart Categories і Text Photos продовжують із того місця, де зупинилися, коли ви залишаєте екран, редагуєте фотографії або повторно відкриваєте застосунок, а кожен екран залишається чутливим під час сканування. TidyByte тепер підтримує ще 15 мов, а стрілки свайпу та мініатюри відредагованих фотографій виправлено. Усе досі працює на вашому пристрої: без облікового запису, без реклами, без підписки.",
  ms: "Imbasan kini berfungsi pada pustaka foto yang sangat besar. Duplicates, Similar Photos, Blurry Photos, Smart Categories dan Text Photos disambung dari tempat ia berhenti apabila anda meninggalkan skrin, mengedit foto atau membuka semula aplikasi, dan setiap skrin kekal responsif semasa imbasan berjalan. TidyByte kini tersedia dalam 15 bahasa lagi, dan kekunci anak panah leret serta lakaran foto yang diedit telah dibetulkan. Semuanya masih berjalan pada peranti anda: tiada akaun, tiada iklan, tiada langganan.",
  ro: "Scanările funcționează acum și pe biblioteci foto foarte mari. Duplicates, Similar Photos, Blurry Photos, Smart Categories și Text Photos reiau de unde au rămas când părăsești ecranul, editezi fotografii sau redeschizi aplicația, iar fiecare ecran rămâne receptiv în timpul scanării. TidyByte vorbește acum încă 15 limbi, iar tastele săgeată pentru glisare și miniaturile fotografiilor editate au fost reparate. Totul rulează în continuare pe dispozitivul tău: fără cont, fără reclame, fără abonament.",
  cs: "Skenování nyní funguje i na velmi velkých fotoknihovnách. Duplicates, Similar Photos, Blurry Photos, Smart Categories a Text Photos pokračují tam, kde skončily, když obrazovku opustíte, upravíte fotky nebo aplikaci znovu otevřete, a každá obrazovka zůstává citlivá i během skenování. TidyByte nyní umí dalších 15 jazyků a šipky pro přejetí i miniatury upravených fotek jsou opravené. Vše stále běží na vašem zařízení: bez účtu, bez reklam, bez předplatného.",
  el: "Η σάρωση λειτουργεί πλέον σε πολύ μεγάλες βιβλιοθήκες φωτογραφιών. Τα Duplicates, Similar Photos, Blurry Photos, Smart Categories και Text Photos συνεχίζουν από εκεί που σταμάτησαν όταν φεύγετε από την οθόνη, επεξεργάζεστε φωτογραφίες ή ανοίγετε ξανά την εφαρμογή, και κάθε οθόνη παραμένει αποκριτική κατά τη σάρωση. Το TidyByte μιλά πλέον άλλες 15 γλώσσες και τα βέλη σάρωσης και οι μικρογραφίες των επεξεργασμένων φωτογραφιών διορθώθηκαν. Όλα εξακολουθούν να λειτουργούν στη συσκευή σας: χωρίς λογαριασμό, χωρίς διαφημίσεις, χωρίς συνδρομή.",
  sv: "Skanningar fungerar nu på mycket stora fotobibliotek. Duplicates, Similar Photos, Blurry Photos, Smart Categories och Text Photos fortsätter där de slutade när du lämnar skärmen, redigerar foton eller öppnar appen igen, och varje skärm förblir responsiv under en skanning. TidyByte talar nu ytterligare 15 språk, och sveppilarna samt miniatyrerna för redigerade foton är åtgärdade. Allt körs fortfarande på din enhet: inget konto, inga annonser, ingen prenumeration.",
  ur: "اسکیننگ اب بہت بڑی فوٹو لائبریریوں پر بھی کام کرتی ہے۔ اسکرین چھوڑنے، تصاویر میں ترمیم کرنے یا ایپ دوبارہ کھولنے کے بعد Duplicates، Similar Photos، Blurry Photos، Smart Categories اور Text Photos وہیں سے جاری رہتے ہیں جہاں رُکے تھے، اور اسکین کے دوران ہر اسکرین جواب دیتی رہتی ہے۔ TidyByte اب مزید 15 زبانوں میں دستیاب ہے، اور سوائپ تیر کلیدیں اور ترمیم شدہ تصاویر کے تھمب نیلز درست کر دیے گئے ہیں۔ سب کچھ اب بھی آپ کے آلے پر چلتا ہے: کوئی اکاؤنٹ نہیں، کوئی اشتہار نہیں، کوئی سبسکرپشن نہیں۔",
  or: "ସ୍କାନ୍ ଏବେ ବହୁତ ବଡ଼ ଫଟୋ ଲାଇବ୍ରେରୀରେ ମଧ୍ୟ କାମ କରେ। ସ୍କ୍ରିନ୍ ଛାଡ଼ିବା, ଫଟୋ ସମ୍ପାଦନା କରିବା କିମ୍ବା ଆପ୍ ପୁଣି ଖୋଲିବା ପରେ Duplicates, Similar Photos, Blurry Photos, Smart Categories ଏବଂ Text Photos ଯେଉଁଠାରେ ବନ୍ଦ ହୋଇଥିଲେ ସେଠାରୁ ଆଗକୁ ବଢ଼ନ୍ତି, ଏବଂ ସ୍କାନ୍ ଚାଲିବା ସମୟରେ ପ୍ରତ୍ୟେକ ସ୍କ୍ରିନ୍ ପ୍ରତିକ୍ରିୟାଶୀଳ ରହେ। TidyByte ଏବେ ଆଉ 15 ଭାଷାରେ କଥା କହେ, ଏବଂ ସ୍ୱାଇପ୍ ତୀର କି ଓ ସମ୍ପାଦିତ ଫଟୋର ଥମ୍ବନେଲ୍ ଠିକ୍ ହୋଇଛି। ସବୁକିଛି ଏବେ ବି ଆପଣଙ୍କ ଡିଭାଇସରେ ଚାଲେ: କୌଣସି ଆକାଉଣ୍ଟ ନାହିଁ, କୌଣସି ବିଜ୍ଞାପନ ନାହିଁ, କୌଣସି ସଦସ୍ୟତା ନାହିଁ।",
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
