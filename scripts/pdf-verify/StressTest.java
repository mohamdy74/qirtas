import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.io.MemoryUsageSetting;

/**
 * Large-file stress test for the Qirtas PDF toolkit (user request 2026-12-08).
 *
 * Fixtures (generated, out/stress/):
 *  - 50 high-res JPEGs, 3000x4000 (phone-camera size), ~1.5-2 MB each
 *  - a 200-page PDF (image page + "PAGE n" label per page)
 *  - a 100+ MB PDF (pages embedding a ~1.8 MB JPEG until the file tops 100 MB)
 *
 * Tests (each prints duration + peak heap sampled during the run):
 *  1. imagesToPdf-50 — 50 high-res images -> one PDF (file-based embedding, no decode)
 *  2. merge-200-plus-big — 200-page PDF + 100 MB PDF, temp-file backed merge
 *  3. split-200 — extract pages 50..150 from the 200-page PDF
 *  4. reorder-200 — reverse the 200-page PDF
 *  5. compress-200 — render each page at 150 DPI -> re-embed, one page at a time
 *  6. render-all-200 — render every page at 96 DPI, discard immediately (thumbnail-on-demand)
 *  7. export-images-200 — render each page at 150 DPI -> JPEG file, recycle (streaming export)
 *  8. badpath-list-load — loads ALL 200 page renders into a List at once (the OLD
 *     PdfTools.pdfToImages pattern). Run separately: `java ... StressTest badpath`.
 *     Expected to OOM under -Xmx512m — that is the honest limit of the old pattern.
 *
 * Run: javac -cp libs/* StressTest.java && java -Xmx512m -cp .:libs/* StressTest
 *      (then again without -Xmx512m for absolute timings)
 *
 * Boundary: desktop PDFBox 2.0.31 mirrors PdfBox-Android 2.0.3.0 (same 2.0
 * codebase/APIs) for these operations. Android Bitmap is ARGB_8888, 4 bytes/px,
 * same as BufferedImage TYPE_INT_ARGB here, so heap behaviour transfers;
 * the Android-only paths (SAF, PrintManager, android.graphics.pdf.PdfDocument
 * in PdfExporter) cannot run on the JVM and are NOT covered here.
 */
public class StressTest {

    static File OUT = new File("out/stress");
    static long peakHeap = 0;

    static void sampleHeap() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        if (used > peakHeap) peakHeap = used;
    }

    static void resetPeak() { peakHeap = 0; System.gc(); }

    static String mb(long bytes) { return String.format("%.1f MB", bytes / 1024.0 / 1024.0); }

    public static void main(String[] args) throws Exception {
        OUT.mkdirs();
        if (args.length > 0 && args[0].equals("badpath")) {
            badpathListLoad();
            return;
        }
        System.out.println("max heap: " + mb(Runtime.getRuntime().maxMemory()));

        System.out.println("\n== generating fixtures ==");
        long t0 = System.nanoTime();
        List<File> hires = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            hires.add(makePhotoJpeg(new File(OUT, String.format("img-%03d.jpg", i)), 3000, 4000, i));
        }
        File pageJpeg = makePhotoJpeg(new File(OUT, "page-photo.jpg"), 1200, 1600, 7);
        File pdf200 = makeLabeledPdf(new File(OUT, "test-200page.pdf"), 200, pageJpeg);
        File pdfBig = makeBigPdf(new File(OUT, "test-100mb.pdf"), pageJpeg);
        System.out.printf("fixtures in %.1fs: 50 hi-res JPEGs, 200-page PDF (%s), big PDF (%s)%n",
            (System.nanoTime() - t0) / 1e9, mb(pdf200.length()), mb(pdfBig.length()));

        testImagesToPdf(hires);
        testMerge(pdf200, pdfBig);
        testSplit(pdf200);
        testReorder(pdf200);
        testCompress(pdf200);
        testRenderAll(pdf200);
        testExportImages(pdf200);
        System.out.println("\nALL STRESS TESTS PASSED");
    }

    /** Photo-like JPEG: gradient sky + noise speckle + a dark rectangle ("text block"). */
    static File makePhotoJpeg(File out, int w, int h, int seed) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Random r = new Random(seed);
        for (int y = 0; y < h; y += 8) {
            int v = 200 - (y * 120 / h);
            g.setColor(new Color(v, v, 210));
            g.fillRect(0, y, w, 8);
        }
        g.setColor(Color.WHITE);
        g.fillRect(w / 10, h / 5, w * 4 / 5, h / 2);
        g.setColor(Color.DARK_GRAY);
        for (int i = 0; i < 40; i++) {
            g.fillRect(w / 10 + 20, h / 5 + 20 + i * (h / 2 - 40) / 40, w * 3 / 5, 3);
        }
        for (int i = 0; i < 20000; i++) {
            g.setColor(new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)));
            g.fillRect(r.nextInt(w), r.nextInt(h), 2, 2);
        }
        g.dispose();
        writeJpeg(img, out, 0.92f);
        img.flush();
        return out;
    }

    static void writeJpeg(BufferedImage img, File out, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam p = writer.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(quality);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new javax.imageio.IIOImage(img, null, null), p);
        }
        writer.dispose();
    }

    static File makeLabeledPdf(File out, int pages, File photo) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 1; i <= pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                PDImageXObject image = PDImageXObject.createFromFileByContent(photo, doc);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(image, 0, 0, page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
                    cs.beginText();
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 24);
                    cs.newLineAtOffset(40, 40);
                    cs.showText("PAGE " + i);
                    cs.endText();
                }
            }
            doc.save(out);
        }
        return out;
    }

    /** Embeds the same JPEG once per page until the file tops 100 MB. */
    static File makeBigPdf(File out, File photo) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            int n = 0;
            do {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                PDImageXObject image = PDImageXObject.createFromFileByContent(photo, doc);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(image, 0, 0, page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
                }
                n++;
                // Save incrementally to check size without holding everything twice.
                doc.save(out);
            } while (out.length() < 100L * 1024 * 1024 && n < 200);
            System.out.println("big PDF: " + n + " pages");
        }
        return out;
    }

    static void testImagesToPdf(List<File> images) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File out = new File(OUT, "from-50-images.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (File f : images) {
                PDImageXObject image = PDImageXObject.createFromFileByContent(f, doc);
                PDPage page = new PDPage(new PDRectangle(image.getWidth(), image.getHeight()));
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(image, 0, 0, image.getWidth(), image.getHeight());
                }
                sampleHeap();
            }
            doc.save(out);
        }
        int pages;
        try (PDDocument doc = PDDocument.load(out)) { pages = doc.getNumberOfPages(); }
        System.out.printf("1. images->PDF 50 hi-res: %.1fs, peak heap %s, out %s, pages %d %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), mb(out.length()), pages,
            pages == 50 ? "PASS" : "FAIL");
        if (pages != 50) throw new AssertionError("imagesToPdf page count");
    }

    static void testMerge(File a, File b) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File out = new File(OUT, "merged-200-big.pdf");
        PDFMergerUtility merger = new PDFMergerUtility();
        merger.setDestinationFileName(out.getAbsolutePath());
        merger.addSource(a);
        merger.addSource(b);
        merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly());
        sampleHeap();
        int pages, expectA, expectB;
        try (PDDocument d = PDDocument.load(a)) { expectA = d.getNumberOfPages(); }
        try (PDDocument d = PDDocument.load(b)) { expectB = d.getNumberOfPages(); }
        try (PDDocument d = PDDocument.load(out)) { pages = d.getNumberOfPages(); }
        System.out.printf("2. merge 200p + %s: %.1fs, peak heap %s, out %s, pages %d (expect %d) %s%n",
            mb(b.length()), (System.nanoTime() - t0) / 1e9, mb(peakHeap), mb(out.length()),
            pages, expectA + expectB, pages == expectA + expectB ? "PASS" : "FAIL");
        if (pages != expectA + expectB) throw new AssertionError("merge page count");
    }

    static String pageLabel(File pdf, int zeroBased) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(zeroBased + 1);
            stripper.setEndPage(zeroBased + 1);
            return stripper.getText(doc).trim();
        }
    }

    static void testSplit(File pdf200) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File out = new File(OUT, "split-50-150.pdf");
        try (PDDocument doc = PDDocument.load(pdf200)) {
            try (PDDocument single = new PDDocument()) {
                for (int i = 49; i <= 149; i++) single.importPage(doc.getPage(i));
                single.save(out);
            }
        }
        sampleHeap();
        int pages;
        try (PDDocument d = PDDocument.load(out)) { pages = d.getNumberOfPages(); }
        String first = pageLabel(out, 0), last = pageLabel(out, pages - 1);
        boolean ok = pages == 101 && first.contains("PAGE 50") && last.contains("PAGE 150");
        System.out.printf("3. split 50..150: %.1fs, peak heap %s, pages %d, first '%s', last '%s' %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), pages, first, last, ok ? "PASS" : "FAIL");
        if (!ok) throw new AssertionError("split");
    }

    static void testReorder(File pdf200) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File out = new File(OUT, "reordered-200.pdf");
        try (PDDocument doc = PDDocument.load(pdf200)) {
            try (PDDocument rev = new PDDocument()) {
                for (int i = doc.getNumberOfPages() - 1; i >= 0; i--) rev.importPage(doc.getPage(i));
                rev.save(out);
            }
        }
        sampleHeap();
        String first = pageLabel(out, 0), last;
        int pages;
        try (PDDocument d = PDDocument.load(out)) { pages = d.getNumberOfPages(); }
        last = pageLabel(out, pages - 1);
        boolean ok = pages == 200 && first.contains("PAGE 200") && last.contains("PAGE 1");
        System.out.printf("4. reorder reverse 200p: %.1fs, peak heap %s, first '%s', last '%s' %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), first, last, ok ? "PASS" : "FAIL");
        if (!ok) throw new AssertionError("reorder");
    }

    /** Mirrors PdfTools.compress: render -> encode -> embed -> recycle, one page at a time. */
    static void testCompress(File pdf200) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File out = new File(OUT, "compressed-200.pdf");
        File tmpDir = new File(OUT, "compress-tmp");
        tmpDir.mkdirs();
        try (PDDocument doc = PDDocument.load(pdf200)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            try (PDDocument o = new PDDocument()) {
                for (int i = 0; i < doc.getNumberOfPages(); i++) {
                    BufferedImage bmp = renderer.renderImageWithDPI(i, 150);
                    File tmp = new File(tmpDir, "p" + i + ".jpg");
                    writeJpeg(bmp, tmp, 0.92f);
                    bmp.flush();
                    float wPt = bmp.getWidth() * 72f / 150f;
                    float hPt = bmp.getHeight() * 72f / 150f;
                    PDPage page = new PDPage(new PDRectangle(wPt, hPt));
                    o.addPage(page);
                    PDImageXObject image = PDImageXObject.createFromFileByContent(tmp, o);
                    try (PDPageContentStream cs = new PDPageContentStream(o, page)) {
                        cs.drawImage(image, 0, 0, wPt, hPt);
                    }
                    tmp.delete();
                    if (i % 20 == 0) sampleHeap();
                }
                o.save(out);
            }
        }
        sampleHeap();
        int pages;
        try (PDDocument d = PDDocument.load(out)) { pages = d.getNumberOfPages(); }
        System.out.printf("5. compress 200p @150dpi q92: %.1fs, peak heap %s, in %s -> out %s, pages %d %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), mb(pdf200.length()), mb(out.length()),
            pages, pages == 200 ? "PASS" : "FAIL");
        if (pages != 200) throw new AssertionError("compress page count");
    }

    /** Mirrors thumbnail-on-demand: one render at a time, discarded immediately. */
    static void testRenderAll(File pdf200) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        int n = 0;
        try (PDDocument doc = PDDocument.load(pdf200)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                BufferedImage bmp = renderer.renderImageWithDPI(i, 96);
                bmp.flush();
                n++;
                if (i % 10 == 0) sampleHeap();
            }
        }
        sampleHeap();
        System.out.printf("6. render-all 200p @96dpi one-at-a-time: %.1fs, peak heap %s, pages %d %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), n, n == 200 ? "PASS" : "FAIL");
        if (n != 200) throw new AssertionError("render-all");
    }

    /** Mirrors the FIXED streaming export: render -> write file -> recycle, per page. */
    static void testExportImages(File pdf200) throws IOException {
        resetPeak();
        long t0 = System.nanoTime();
        File dir = new File(OUT, "exported-images");
        dir.mkdirs();
        int n = 0;
        try (PDDocument doc = PDDocument.load(pdf200)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                BufferedImage bmp = renderer.renderImageWithDPI(i, 150);
                writeJpeg(bmp, new File(dir, "p" + (i + 1) + ".jpg"), 0.92f);
                bmp.flush();
                n++;
                if (i % 20 == 0) sampleHeap();
            }
        }
        sampleHeap();
        System.out.printf("7. export-images 200p @150dpi streaming: %.1fs, peak heap %s, files %d %s%n",
            (System.nanoTime() - t0) / 1e9, mb(peakHeap), n, n == 200 ? "PASS" : "FAIL");
        if (n != 200) throw new AssertionError("export-images");
    }

    /** The OLD pattern: hold every page render in a List at once. Expect OOM at -Xmx512m. */
    static void badpathListLoad() throws IOException {
        File pdf200 = new File(OUT, "test-200page.pdf");
        if (!pdf200.exists()) {
            System.out.println("badpath needs fixtures first — run without args once, then badpath");
            return;
        }
        resetPeak();
        long t0 = System.nanoTime();
        List<BufferedImage> all = new ArrayList<>();
        try (PDDocument doc = PDDocument.load(pdf200)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                all.add(renderer.renderImageWithDPI(i, 150));
                if (i % 10 == 0) {
                    sampleHeap();
                    System.out.printf("  loaded %d pages, heap %s%n", i + 1, mb(peakHeap));
                }
            }
        }
        System.out.printf("badpath: loaded %d pages in %.1fs, peak heap %s — NO OOM (unexpected at this heap)%n",
            all.size(), (System.nanoTime() - t0) / 1e9, mb(peakHeap));
    }
}
