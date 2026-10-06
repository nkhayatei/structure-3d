import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:share_plus/share_plus.dart';

class HeadCapGuide extends StatelessWidget {
  const HeadCapGuide({super.key});
  Future<void> _sharePattern(BuildContext context) async {
    try {
      final data =
          await rootBundle.load('assets/head_cap/head-cap-prototype.pdf');
      final instructions =
          await rootBundle.load('assets/head_cap/head-cap-sewing-guide.pdf');
      if (!context.mounted) return;
      final box = context.findRenderObject() as RenderBox?;
      await Share.shareXFiles(
        [
          XFile.fromData(
              data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes),
              mimeType: 'application/pdf',
              name: 'head-cap-infant-fabric-roll.pdf'),
          XFile.fromData(
              instructions.buffer.asUint8List(
                  instructions.offsetInBytes, instructions.lengthInBytes),
              mimeType: 'application/pdf',
              name: 'head-cap-infant-print-sew-guide.pdf'),
        ],
        subject: 'الگوی چاپ رول و دوخت کلاه SC20 ـ سایزهای ۳۲ تا ۵۲ سانتی‌متر',
        sharePositionOrigin:
            box == null ? null : box.localToGlobal(Offset.zero) & box.size,
      );
    } catch (e) {
      if (context.mounted)
        ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text('باز کردن الگوی چاپی انجام نشد: $e')));
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: const Text('کلاه و نشانگرهای اسکن سر')),
        body: ListView(padding: const EdgeInsets.all(20), children: [
          FilledButton.icon(
              onPressed: () => _sharePattern(context),
              icon: const Icon(Icons.picture_as_pdf),
              label: const Text('دریافت PDF دوخت و چاپ نشانگرها')),
          const Text(
              'نقشهٔ رول: ۸۰ × ۲۴۶ سانتی‌متر؛ سایزهای ۳۲ تا ۵۲ با فاصلهٔ ۲ سانتی‌متر. هر سایز در یک صفحهٔ جدا با ابعاد ۴۰ × ۴۰ هم آمده است. اندازه را با دور سر و آزمون دوخت انتخاب کنید؛ یک اندازه برای تمام سنین مناسب نیست.'),
          const Text('کلاه SC20',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          const SizedBox(height: 12),
          const Image(
              image: AssetImage('assets/head_cap/marker_sheet_preview.png')),
          const SizedBox(height: 16),
          const Text(
              'دایره‌های نقطه‌دار کدهای یکتا دارند؛ از نشانگرهای مربعی تصویر مرجع استفاده نمی‌شود. این کلاه فقط در حالت «سر» به بازسازی متصل است.'),
          const SizedBox(height: 16),
          const Text(
              'جلو: خورشید ☀  ·  راستِ پوشنده: لوزی ◇\nپشت: موج ≋  ·  چپِ پوشنده: مثلث △\nتاج: ستاره ☆  ·  کد ۴۸',
              style: TextStyle(fontSize: 17, height: 1.6)),
          const SizedBox(height: 16),
          const Text(
              'هر کلاه ۸ قطعه و یک قطعهٔ تاج دارد؛ خود کدها روی پارچه چاپ می‌شوند. خاکستری: برش؛ خط‌چین آبی: دوخت با جای درز ۶ میلی‌متر؛ لبهٔ پایین: دو بار برگردان ۵ میلی‌متری. در ۱۰۰٪ چاپ و خط کنترل ۱۰۰ میلی‌متری را بعد از تثبیت چاپ اندازه کنید. کدها تکراری یا آینه‌ای نباشند.'),
          const SizedBox(height: 16),
          const Text(
              'راهنماهای جلو/چپ/راست جایگزین نشانه‌های آناتومیک نیستند. شمارش کدها درصد پوشش سطح سر نیست.'),
          const SizedBox(height: 16),
          const Text(
              'در این نمونه، قوس تاج نصف دور سر فرض شده است؛ این نسبت باید برای فرد کنترل شود. کشسانی و جمع‌شدگی پارچه اندازهٔ نهایی را تغییر می‌دهد؛ درصد کشش در الگو فرض نشده است. چین، لغزش و تغییر شکل شدید کدها به اسکن آسیب می‌زند. مقیاس از مسیر دوربین AR است، نه اندازهٔ چاپی کد.'),
          const SizedBox(height: 16),
          const Text(
              'اسکن، سطح بیرونی کلاه را بازسازی می‌کند. نسخهٔ فعلی به هدف ثابت نیاز دارد؛ جبران حرکت سر و کاربرد بالینی نوزاد هنوز اعتبارسنجی نشده‌اند. آزمون اولیه روی مانکن انجام شود.',
              style: TextStyle(color: Colors.amber)),
        ]),
      );
}
