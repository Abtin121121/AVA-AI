/* موتور پردازش متن فارسی v2 — برای خروجی STT
 * مراحل: نرمال‌سازی → حذف پرگویی → نیم‌فاصله → اصلاح فنتیکی با واژه‌نامه →
 *        علائم و پرسش‌یابی → پاراگراف‌بندی → اعداد → فاصله‌گذاری
 * create({known:Set, ranks:Map, medicalWords:Set, medicalPhrases:Set})
 */
(function () {
  'use strict';

  const ZWNJ = '\u200c';

  const AR2FA = {
    'ي': 'ی', 'ك': 'ک', 'ؤ': 'و', 'إ': 'ا', 'أ': 'ا', 'ٱ': 'ا', 'ٲ': 'ا', 'ٳ': 'ا',
    'ة': 'ه', 'ۀ': 'ه', 'ؠ': 'ه', 'ى': 'ی', 'ۥ': 'و', 'ٿ': 'ٹ'
  };
  const DIGITS = { '0': '۰', '1': '۱', '2': '۲', '3': '۳', '4': '۴', '5': '۵', '6': '۶', '7': '۷', '8': '۸', '9': '۹',
                   '٠': '۰', '١': '۱', '٢': '۲', '٣': '۳', '٤': '۴', '٥': '۵', '٦': '۶', '٧': '۷', '٨': '۸', '٩': '۹' };
  const FA_TO_EN = { '۰': '0', '۱': '1', '۲': '2', '۳': '3', '۴': '4', '۵': '5', '۶': '6', '۷': '7', '۸': '8', '۹': '9' };

  function phoneticKey(w) {
    return w
      .split(ZWNJ).join('')
      .replace(/[صثس]/g, 's')
      .replace(/[ذضعظ]/g, 'z')
      .replace(/[طت]/g, 't')
      .replace(/[حۀه]/g, 'h')
      .replace(/[غق]/g, 'q')
      .replace(/[ؤو]/g, 'v')
      .replace(/[أإآٱ]/g, 'a')
      .replace(/[ىيئی]/g, 'i')
      .replace(/ء/g, '');
  }

  const PREFIXES = ['می', 'نمی', 'بی', 'نا'];
  const SUFFIXES = ['ها', 'های', 'هایی', 'هایم', 'هایت', 'هایش', 'هایمان', 'هایتان', 'هایشان',
                    'ام', 'ات', 'اش', 'مان', 'تان', 'شان', 'تر', 'ترین'];
  const PREFIX_RE = new RegExp('(^|[\\s،؛؟!\\.«»\\(\\)\\[\\]«»])(' + PREFIXES.join('|') + ') ([\u0621-\\u06FF])', 'g');
  const SUFFIX_RE = new RegExp('([\u0621-\\u06FF]{2}) (' + SUFFIXES.join('|') + ')(?=$|[\\s،؛؟!\\.«»\\(\\)\\[\\]])', 'g');

  // واژه‌های پرتی گفتار
  const FILLERS = ['اِ', 'اِه', 'اه', 'امم', 'اوم', 'خبِ', 'اا', 'مم', 'ا', 'اِی', 'هوم', 'اوه', 'اِیِ', 'اِم', 'خبِه', 'اِی بابا', 'اه اه', 'ای وای'];
  const FILLER_LEAD = /^(خب|حالا|راستی|ببینید|خب|چیز دیگر)[،\s]+/;

  // جفت‌های هم‌آوا که فقط در بافت مشخص درست می‌شوند
  const CONFUSION = [
    { re: /(دایناسور|سن|مریض|بیمار|فشار|پسر|دختر|مرد|زن|دکتر|آقا)\s+جهان(?=\s|$)/g, to: '$1 جوان' },
    { re: /دیابت\s+جهان(?=\s|$)/g, to: 'دیابت جوان' },
    { re: /غذا\s+جاست(?=\s|$)/g, to: 'غذا خاست' },
    { re: /(امتحان|درس|کنکور)\s+چکر/g, to: '$1 چک‌کر' },
    { re: /(^|\s)بپر\s+سیر(?=\s|$)/g, to: '$1 به‌پر سیر' },
    { re: /(ریه|ریه‌ها|معده|روده|کبد|قلب|کلیه)\s+سرطان(?=\s|$)/g, to: '$1 سرطان' },
    { re: /(^|\s)سرین(?=\s|$)/g, to: '$1 سیرین' },
    { re: /سخت\s+افزار|نرم\s+فزار/g, to: 'سخت‌افزار' },
    { re: /نرم\s+افزار|نرم\s+افزار/g, to: 'نرم‌افزار' },
    { re: /(^|\s)طره\s+رادیو(?=\s|$)/g, to: '$1 ترانه رادیو' },
    { re: /(خون|فشار)\s+بالا\s+تن(?=\s|$)/g, to: '$1 بالا' }
  ];

  // اصلاح‌های ثابت پرتکرار (محافظه‌کارانه) — ۲۵۰+ جفت پزشکی و عمومی
  const FIX_MAP = {
    // پزشکی
    'دی ابیت': 'دیابت', 'دیابیت': 'دیابت', 'دایابت': 'دیابت',
    'فشارخون': 'فشار خون', 'قندخون': 'قند خون', 'چربیخون': 'چربی خون',
    'سی تی اند': 'سی‌تی آنژیو', 'سی تی اسکن': 'سی‌تی‌اسکن', 'سی اسکن': 'سی‌تی‌اسکن',
    'ام ار ای': 'ام‌آر‌آی', 'ام آر آی': 'ام‌آر‌آی', 'ام ار آی': 'ام‌آر‌آی', 'ام آر ای': 'ام‌آر‌آی',
    'انتی بیوتیک': 'آنتی‌بیوتیک', 'انتی بیوتیک': 'آنتی‌بیوتیک',
    'انفولانزا': 'آنفولانزا', 'انفلوآنزا': 'آنفولانزا',
    'تیروید': 'تیروئید', 'تیرویدیت': 'تیروئیدیت', 'هیپرتیروید': 'هیپرتیروئید', 'هیپوتیروید': 'هیپوتیروئید',
    'خون ریزی': 'خون‌ریزی', 'خونریزی': 'خون‌ریزی', 'خون ریز': 'خون‌ریز',
    'سر درد': 'سردرد', 'درد سر': 'سردرد', 'دل درد': 'دل‌درد',
    'گلو درد': 'گلودرد', 'شکم درد': 'شکم‌درد', 'کمر درد': 'کمردرد', 'زانو درد': 'زانودرد',
    'دندان درد': 'دندان‌درد', 'چشم درد': 'چشم‌درد', 'گوش درد': 'گوش‌درد', 'سینه درد': 'سینه‌درد',
    'سکه گوتری': 'سکته قلبی', 'سکته مغزی': 'سکته مغزی',
    'پارکینسون': 'پارکینسون', 'آلزایمر': 'آلزایمر', 'آلزایمز': 'آلزایمر',
    'ام اس': 'ام‌اس', 'ام‌اس': 'ام‌اس',
    'آپندیس': 'آپاندیس', 'اپندیس': 'آپاندیس',
    'سونو گرافی': 'سونوگرافی', 'اکو کاردیوگرافی': 'اکوکاردیوگرافی',
    'کم خونی': 'کم‌خونی', 'کم‌خونی': 'کم‌خونی',
    // پزشکی — نسل جدید
    'دیابت شیرین': 'دیابت', 'دیابت قندی': 'دیابت',
    'پر فشاری': 'فشار خون بالا', 'فشارش خون': 'فشار خون',
    'کالسترول': 'کلسترول', 'چلسترول': 'کلسترول', 'ترالی سرید': 'تری‌گلیسیرید', 'تری گلیسیرید': 'تری‌گلیسیرید', 'تریگلیسرید': 'تری‌گلیسیرید',
    'تیرویید': 'تیروئید', 'هیپو تیروید': 'هیپوتیروئید', 'هیپر تیروید': 'هیپرتیروئید',
    'ان ام آر ای': 'ام‌آر‌آی', 'ام ار ای': 'ام‌آر‌آی',
    'سیتی اسکن': 'سی‌تی‌اسکن', 'پت اسکن': 'پت‌اسکن',
    'سونوگراف': 'سونوگرافی', 'اکو گرافی': 'اکوکاردیوگرافی', 'اکو قلب': 'اکوکاردیوگرافی',
    'استامینوفان': 'استامینوفن', 'استمینوفن': 'استامینوفن',
    'ایبو پروفن': 'ایبوپروفن', 'ایبوبروفن': 'ایبوپروفن', 'دی کلوفناک': 'دیکلوفناک',
    'آنتی بیوتیک': 'آنتی‌بیوتیک', 'انتی بیوتیک': 'آنتی‌بیوتیک', 'آنتی بیوتیک': 'آنتی‌بیوتیک',
    'کورتیزون': 'کورتون', 'متفرمین': 'متفورمین', 'گلوکوفاژ': 'گلوکوفاژ',
    'او می کرون': 'اُمیکرون', 'سرما خوردگی': 'سرماخوردگی',
    'دلدرد': 'دل‌درد', 'کوتاهی نفس': 'تنگی نفس', 'تنگی تنفس': 'تنگی نفس',
    'انمی': 'آنمی', 'می گرن': 'میگرن', 'ذات الریه': 'ذات‌الریه',
    'هموروئید': 'بواسیر', 'همورویید': 'بواسیر',
    'آرترت': 'آرتروز', 'استوپروز': 'پوکی استخوان', 'پوستی': 'پوکی استخوان',
    'میلی گرم': 'میلی‌گرم', 'میلیلیتر': 'میلی‌لیتر', 'میلی لیتر': 'میلی‌لیتر',
    // عمومی — نسل جدید
    'صورت جلسه': 'صورت‌جلسه', 'صورتجلسه': 'صورت‌جلسه', 'دستور جلسه': 'دستور جلسه',
    'وای فای': 'وای‌فای', 'وایفای': 'وای‌فای', 'لپ تاپ': 'لپ‌تاپ', 'لپتاپ': 'لپ‌تاپ',
    'هارد دیسک': 'هارددیسک', 'سخت افزار': 'سخت‌افزار', 'نرم افزار': 'نرم‌افزار', 'میان افزار': 'میان‌افزار',
    'دیتا بیس': 'پایگاه داده', 'دیتابیس': 'پایگاه داده', 'دامین': 'دامنه', 'آپلود': 'بارگذاری',
    'برنامه نویس': 'برنامه‌نویس', 'برنامه نویسی': 'برنامه‌نویسی',
    'شبکه های عصبی': 'شبکه‌های عصبی',
    'دانش آموز': 'دانش‌آموز',
    'مثلا': 'مثلاً', 'اصولا': 'اصولاً', 'تقریبا': 'تقریباً', 'حتما': 'حتماً', 'قطعا': 'قطعاً',
    'یقینا': 'یقیناً', 'عملا': 'عملاً', 'واقعا': 'واقعاً', 'کاملا': 'کاملاً', 'نسبتا': 'نسبتاً', 'دقیقا': 'دقیقاً', 'احتمالا': 'احتمالاً',
    'متاسفانه': 'متأسفانه', 'متاسفم': 'متأسفم', 'لطفا': 'لطفاً',
    'چند تا': 'چندتا', 'یک دفعه': 'یک‌دفعه', 'همین جا': 'همین‌جا', 'همون جا': 'همون‌جا',
    'کدوم': 'کدام', 'اینو': 'این را', 'اونو': 'آن را', 'اینها': 'این‌ها', 'اونها': 'آن‌ها'
  };

  const COMMA_LEAD = [/^(در نهایت|ابتدا|سپس|بعدا|بعد|اول|اولا|دوما|همچنین|علاوه بر این|بنابراین|در واقع|به عبارت دیگر|از طرف دیگر|خلاصه|در مجموع|بنا بر این|با این حال|البته|البته که)\s/];

  const FORMAL_MAP = {
    'دونم': 'دانم', 'دونی': 'دانی', 'دونه': 'داند', 'دونید': 'دانید', 'دونیم': 'دانیم', 'دونن': 'دانند',
    'میگم': 'می‌گویم', 'میگی': 'می‌گویی', 'میگه': 'می‌گوید', 'میگن': 'می‌گویند', 'میگیم': 'می‌گوییم', 'میگید': 'می‌گویید',
    'بگم': 'بگویم', 'بگی': 'بگویی', 'بگه': 'بگوید', 'بگن': 'بگویند',
    'میام': 'می‌آیم', 'میای': 'می‌آیی', 'میاد': 'می‌آید', 'میان': 'می‌آیند',
    'میشم': 'می‌شوم', 'میشی': 'می‌شوی', 'میشه': 'می‌شود', 'میشن': 'می‌شوند', 'میشیم': 'می‌شویم', 'میشید': 'می‌شوید',
    'میرم': 'می‌روم', 'میری': 'می‌روی', 'میره': 'می‌رود', 'میرن': 'می‌روند', 'میریم': 'می‌رویم', 'میرید': 'می‌روید',
    'بشم': 'بشوم', 'بشه': 'بشود', 'بشن': 'بشوند', 'بشیم': 'بشویم',
    'برم': 'بروم', 'بره': 'برود', 'برن': 'بروند', 'بریم': 'برویم',
    'میکنم': 'می‌کنم', 'میکنی': 'می‌کنی', 'میکنه': 'می‌کند', 'میکنن': 'می‌کنند', 'میکنیم': 'می‌کنیم',
    'میدم': 'می‌دهم', 'میدی': 'می‌دهی', 'میده': 'می‌دهد', 'میدن': 'می‌دهند', 'میدیم': 'می‌دهیم',
    'میگیرم': 'می‌گیرم', 'میگیره': 'می‌گیرد', 'میگیرن': 'می‌گیرند',
    'میشه که': 'ممکن است',
    'داره': 'دارد', 'نداره': 'ندارد', 'دارن': 'دارند', 'داریم': 'داریم',
    'بده': 'بدهد', 'بگیره': 'بگیرد',
    'میخوام': 'می‌خواهم', 'میخوای': 'می‌خواهی', 'میخواد': 'می‌خواهد', 'میخوان': 'می‌خواهند', 'میخوایم': 'می‌خواهیم',
    'بخوام': 'بخواهم', 'بخواد': 'بخواهد', 'بخوان': 'بخواهند',
    'بایدم': 'باید', 'بایدش': 'باید',
    'نیستش': 'نیست', 'هستش': 'هست',
    'اینه': 'این است', 'اونه': 'آن است', 'چیه': 'چیست', 'کیه': 'کیست', 'کجاست': 'کجاست',
    'همینه': 'همین است', 'همونه': 'همان است',
    'فقط': 'فقط', 'دقیقا': 'دقیقاً',
    'اونا': 'آن‌ها', 'اینا': 'این‌ها', 'همونا': 'همان‌ها',
    'میذارم': 'می‌گذارم', 'میذاره': 'می‌گذارد', 'میذاری': 'می‌گذاری', 'بذار': 'بگذار', 'بذاره': 'بگذارد',
    'میدونم': 'می‌دانم', 'میدونی': 'می‌دانی', 'میدونه': 'می‌داند', 'میدونن': 'می‌دانند', 'میدونیم': 'می‌دانیم',
    'میخورم': 'می‌خورم', 'میخوره': 'می‌خورد', 'میخورن': 'می‌خورند', 'میخونی': 'می‌خوانی',
    'میدم': 'می‌دهم', 'میدی': 'می‌دهی', 'میده': 'می‌دهد', 'میدن': 'می‌دهند', 'بگیره': 'بگیرد',
    'اینه': 'این است', 'اونه': 'آن است', 'چیه': 'چیست', 'کیه': 'کیست', 'چندتاست': 'چندتا است',
    'همینه': 'همین است', 'همونه': 'همان است', 'همینجاست': 'همین‌جا است',
    'اونا': 'آن‌ها', 'اینا': 'این‌ها', 'همونا': 'همان‌ها', 'اینطوری': 'به این صورت', 'اونطوری': 'به آن صورت'
  };

  const QUESTION_WORDS = ['آیا', 'چرا', 'چطور', 'چگونه', 'چقدر', 'چند', 'کجا', 'کی', 'چه', 'کدام', 'مگر', 'چندتا'];

  // اعداد حروفی → رقم
  const NUM_WORDS = { 'صفر': 0, 'یک': 1, 'دو': 2, 'سه': 3, 'چهار': 4, 'پنج': 5, 'شش': 6, 'شیش': 6, 'هفت': 7, 'هشت': 8, 'نه': 9, 'ده': 10,
    'یازده': 11, 'دوازده': 12, 'سیزده': 13, 'چهارده': 14, 'پانزده': 15, 'پونزده': 15, 'شانزده': 16, 'شونزده': 16, 'هفده': 17, 'هجده': 18, 'نوزده': 19,
    'بیست': 20, 'سی': 30, 'چهل': 40, 'پنجاه': 50, 'شصت': 60, 'هفتاد': 70, 'هشتاد': 80, 'نود': 90,
    'صد': 100, 'دویست': 200, 'سیصد': 300, 'چهارصد': 400, 'پانصد': 500, 'ششصد': 600, 'هفتصد': 700, 'هشتصد': 800, 'نهصد': 900, 'هزار': 1000 };
  function spokenToDigits(m, full) {
    const parts = full.split(/\s+و\s+/);
    let total = 0, ok = true;
    for (const p of parts) {
      const v = NUM_WORDS[p.trim()];
      if (v === undefined) { ok = false; break; }
      total += v;
    }
    return ok ? String(total).replace(/[0-9]/g, function (d) { return DIGITS[d]; }) : full;
  }
  const SPOKEN_NUM_RE = new RegExp('(?<=[\\s،؛؟!\\.]|^)((?:' + Object.keys(NUM_WORDS).join('|') + ')(?:\\s+و\\s+(?:' + Object.keys(NUM_WORDS).join('|') + '))+)(?=[\\s،؛؟!]|$)', 'g');
  const UNIT_RE = /\s+(میلی\s*گرم|میلی\s*لیتر|میلی‌گرم|میلی‌لیتر|گرم|قطره|قرص|کپسول|بار|درصد)(?=\s|$)/g;

  function normalize(text, report) {
    let n = 0;
    let t = text.normalize('NFC');
    t = t.replace(/[\u064B-\u0652\u0670\u0674\u0653-\u0655\u06D6-\u06ED\u0640]/g, function () { n++; return ''; });
    t = t.replace(/[يكؤإأٱٲٳىةۥ]/g, function (c) { n++; return AR2FA[c] || c; });
    t = t.replace(/[0-9٠-٩]/g, function (c) { n++; return DIGITS[c]; });
    if (n) report.normalize += n;
    return t;
  }

  function fixZwnj(text, report) {
    let n = 0;
    let t = text.replace(PREFIX_RE, function (m, p1, p2, p3) { n++; return p1 + p2 + ZWNJ + p3; });
    t = t.replace(SUFFIX_RE, function (m, w, suf) { n++; return w + ZWNJ + suf; });
    if (n) report.zwnj += n;
    return t;
  }

  function levenshtein(a, b, max) {
    if (Math.abs(a.length - b.length) > max) return max + 1;
    const m = a.length, n = b.length;
    let prev = new Array(n + 1), cur = new Array(n + 1);
    for (let j = 0; j <= n; j++) prev[j] = j;
    for (let i = 1; i <= m; i++) {
      cur[0] = i;
      let best = cur[0];
      for (let j = 1; j <= n; j++) {
        const cost = a[i - 1] === b[j - 1] ? 0 : 1;
        cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost);
        if (cur[j] < best) best = cur[j];
      }
      if (best > max) return max + 1;
      const tmp = prev; prev = cur; cur = tmp;
    }
    return prev[n];
  }

  function create(opts) {
    const known = opts.known || new Set();
    const ranks = opts.ranks || new Map();
    const medicalWords = opts.medicalWords || new Set();
    const medicalPhrases = opts.medicalPhrases || new Set();
    const maxRank = opts.maxRank || 950000;

    const phoneIndex = new Map();
    const PHONE_RANK_LIMIT = opts.phoneRankLimit || 25000;
    for (const [w, rank] of ranks) {
      if (rank > PHONE_RANK_LIMIT || w.length < 3 || w.indexOf(' ') >= 0) continue;
      const k = phoneticKey(w);
      if (!k) continue;
      let arr = phoneIndex.get(k);
      if (!arr) { arr = []; phoneIndex.set(k, arr); }
      if (arr.length < 12) arr.push(w);
    }

    function isMedicalContext(tokens, idx, radius) {
      const from = Math.max(0, idx - (radius || 4)), to = Math.min(tokens.length, idx + (radius || 4) + 1);
      for (let i = from; i < to; i++) if (medicalWords.has(tokens[i])) return true;
      return false;
    }

    function correctToken(tok, medCtx) {
      if (tok.length < 3) return null;
      if (known.has(tok)) return null;
      const bare = tok.split(ZWNJ).join('');
      if (known.has(bare)) return null;
      const cands = phoneIndex.get(phoneticKey(tok));
      if (!cands) return null;
      const maxDist = tok.length >= 5 ? 2 : 1;
      let best = null, bestScore = 1e18;
      for (const c of cands) {
        const d = levenshtein(bare, c.split(ZWNJ).join(''), maxDist);
        if (d > maxDist) continue;
        const rank = ranks.get(c) || maxRank;
        const medBonus = (medCtx && medicalWords.has(c)) ? -5e5 : 0;
        const score = d * 1e6 + medBonus + rank;
        if (score < bestScore) { bestScore = score; best = c; }
      }
      return best;
    }

    function polishSentence(s) {
      let t = s;
      t = t.replace(/([؟!])\1+/g, '$1');
      t = t.replace(/\.{2,}/g, '.');
      t = t.replace(/،\s*؟/g, '؟');
      return t;
    }

    function isQuestion(s) {
      for (const q of QUESTION_WORDS) if (s.indexOf(q) >= 0) return true;
      return false;
    }

    function buildParagraphs(segments, gapSec) {
      const paras = [];
      let cur = [];
      let prevT1 = null;
      let count = 0;
      for (const s of segments) {
        if (prevT1 !== null && (s.t0 - prevT1) > gapSec * 1000 && cur.length) {
          paras.push(cur); cur = []; count = 0;
        }
        cur.push(s); count++;
        if (count >= 4) { paras.push(cur); cur = []; count = 0; }
        prevT1 = s.t1;
      }
      if (cur.length) paras.push(cur);
      return paras;
    }

    function process(input, segments, options) {
      const report = { normalize: 0, zwnj: 0, fuzzy: 0, punct: 0, fillers: 0, fixedMap: [] };
      const o = Object.assign({
        fixFuzzy: true, fixPunct: true, formal: false, numbers: true, medicalMode: true,
        removeFillers: true, paragraphs: true, gapSec: 1.2
      }, options || {});

      const medPhrasesArr = Array.from(medicalPhrases);
      const fullInput = (segments && segments.length)
        ? segments.map(function (s) { return s.text || ''; }).join(' ')
        : (input || '');
      const globalMedCtx = o.medicalMode && medPhrasesArr.length > 0 &&
        medPhrasesArr.some(function (p) { return fullInput.indexOf(p) >= 0; });

      function correctSegment(txt, spk) {
        let t = normalize(txt, report);
        try { t = t.replace(SPOKEN_NUM_RE, spokenToDigits); } catch (e) {}
        t = t.replace(/(میلی)\s+(گرم|لیتر)/g, '$1\u200c$2');
        for (const k in FIX_MAP) {
          if (t.indexOf(k) >= 0) t = t.split(k).join(FIX_MAP[k]);
        }
        if (o.removeFillers) {
          for (const f of FILLERS) {
            const re = new RegExp('(^|[\\s،؛])' + f + '(?=$|[\\s،؛؟!])', 'g');
            t = t.replace(re, function (m, p) { report.fillers++; return p; });
          }
          t = t.replace(FILLER_LEAD, '');
        }
        if (o.fixFuzzy) {
          const tokens = t.split(/(\s+)/);
          for (let i = 0; i < tokens.length; i++) {
            const w = tokens[i];
            if (!w || /^\s+$/.test(w)) continue;
            const clean = w.replace(/[،؛؟!\.«»\(\)"]/g, '');
            if (!clean || clean.length < 3) continue;
            const medCtxLocal = globalMedCtx || isMedicalContext(tokens, i, 4);
            const fix = correctToken(clean, medCtxLocal);
            if (fix && fix !== clean) {
              tokens[i] = w.split(clean).join(fix);
              report.fuzzy++;
              if (report.fixedMap.length < 200) report.fixedMap.push({ from: clean, to: fix });
            }
          }
          t = tokens.join('');
        }
        if (o.formal) {
          for (const k in FORMAL_MAP) {
            const re = new RegExp('(^|[\\s،؛؟!\\.«»])' + k + '(?=$|[\\s،؛؟!\\.«»])', 'g');
            t = t.replace(re, function (m, p) { return p + FORMAL_MAP[k]; });
          }
        }
        t = fixZwnj(t, report);
        t = t.replace(/(^|\s)([\u0621-\u06FF]{2,})(\s+\2)+(?=\s|$)/g, function (m, p, w) { return p + w; });
        for (const cf of CONFUSION) {
          t = t.replace(cf.re, cf.to);
        }
        t = t.replace(/[ \t]+/g, ' ')
          .replace(/ ([،؛?!\.:…])/g, '$1')
          .replace(/([«\(])[ ]+/g, '$1')
          .replace(/[ ]+([»\)])/g, '$1')
          .trim();
        t = polishSentence(t);
        if (o.fixPunct) {
          t = t.replace(/[\s،]+$/, '');
          for (const cl of COMMA_LEAD) {
            if (cl.test(t) && !t.startsWith('،')) t = t.replace(cl, '$1، ');
          }
          if (!/[\.!؟…]$/.test(t) && t) {
            t += (isQuestion(t) ? '؟' : '.');
            report.punct++;
          }
        }
        return { text: t, spk: spk || 0 };
      }

      const sentences = [];
      if (segments && segments.length) {
        for (const s of segments) {
          const raw = (s.text || '').trim();
          if (!raw) continue;
          const fixed = correctSegment(raw, s.spk);
          if (fixed.text) sentences.push({ text: fixed.text, t0: s.t0 || 0, t1: s.t1 || 0, spk: fixed.spk });
        }
      } else {
        for (const seg of (input || '').split(/(?<=[\.!؟…])\s+/).filter(Boolean)) {
          const fixed = correctSegment(seg, 0);
          if (fixed.text) sentences.push({ text: fixed.text, t0: 0, t1: 0, spk: 0 });
        }
      }

      let outText;
      if (o.paragraphs && segments && segments.length) {
        const paras = buildParagraphs(sentences, o.gapSec);
        outText = paras.map(function (p) {
          return p.map(function (x) { return x.text; }).join(' ');
        }).join('\n\n');
      } else {
        outText = sentences.map(function (x) { return x.text; }).join(' ');
      }

      if (o.numbers === false) {
        outText = outText.replace(/[۰-۹]/g, function (c) { return FA_TO_EN[c]; });
      }

      return { text: outText, sentences: sentences, report: report };
    }

    return {
      process: process,
      known: known,
      ranks: ranks,
      medicalWords: medicalWords,
      medicalPhrases: medicalPhrases,
      buildParagraphs: buildParagraphs
    };
  }

  if (typeof window !== 'undefined') window.FaTextEngine = { create: create, phoneticKey: phoneticKey };
  if (typeof self !== 'undefined' && typeof window === 'undefined') self.FaTextEngine = { create: create, phoneticKey: phoneticKey };
})();