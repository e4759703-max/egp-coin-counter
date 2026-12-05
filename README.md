# عداد العملات المصرية (EGP Coin Counter)

تطبيق أندرويد أبيض وأسود بحواف مدوّرة، يعدّ العملات المصرية من الكاميرا أو المعرض ويقرأ النتيجة صوتيا للمكفوفين.

- النموذج: YOLO11n (TFLite float16) بـ14 فئة، مأخوذ من مشروع [AWN-For-Blind/AWN](https://github.com/AWN-For-Blind/AWN) (تدريب Ultralytics، رخصة AGPL-3.0).
- كاميرا مباشرة: تحلل كل ثانيتين وتعرض العملات والأشياء على الشاشة بدون نطق (نموذج العملات + EfficientDet COCO).
- إيماءات: ضغطتين = (فتح الكاميرا ← تصوير وعد العملات بالصوت ← قراءة النتيجة)، ضغطة مطولة = المعرض / تصوير جديد.

## التحميل
https://github.com/e4759703-max/egp-coin-counter/releases/download/latest/EgpCoinCounter.apk
