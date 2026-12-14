package co.stylemap.media.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;
import java.util.UUID;

/**
 * Guarda imagenes publicas (logos y fotos). Solo acepta PNG y JPEG; las vuelve a codificar, lo que elimina los
 * metadatos (EXIF, GPS) y cualquier contenido extra del archivo, y las reduce a un tamano maximo.
 * SVG no se acepta (puede llevar scripts).
 */
@Service
public class ImageStore {

    /** LOGO: cabe completo en 512 px y conserva transparencia. PHOTO: recorte cuadrado de 640 px para el avatar. */
    public enum Kind {
        LOGO(512), PHOTO(640);

        final int max;

        Kind(int max) {
            this.max = max;
        }
    }

    public record Image(String contentType, byte[] data) {
    }

    public static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    private static final int MAX_STORED_BYTES = 1024 * 1024;
    private static final int MAX_SOURCE_SIDE = 8000;
    private static final String URL_PREFIX = "/api/v1/public/media/";

    private final JdbcClient jdbc;

    public ImageStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Ruta publica relativa a la API; null si no hay imagen. */
    public static String url(UUID id) {
        return id == null ? null : URL_PREFIX + id;
    }

    @Transactional
    public UUID store(UUID actor, byte[] upload, Kind kind) {
        if (upload == null || upload.length == 0) {
            throw invalid("IMAGE_REQUIRED", "Selecciona una imagen.");
        }
        if (upload.length > MAX_UPLOAD_BYTES) {
            throw invalid("IMAGE_TOO_LARGE", "La imagen supera 5 MB.");
        }
        String format = sniff(upload);
        if (format == null) {
            throw invalid("UNSUPPORTED_IMAGE", "Usa una imagen PNG o JPG.");
        }
        BufferedImage source = decode(upload, format);
        BufferedImage out = kind == Kind.PHOTO ? squareCrop(source) : source;
        out = fit(out, kind.max);
        boolean alpha = out.getColorModel().hasAlpha();
        byte[] data;
        String type;
        if (kind == Kind.LOGO && alpha) {
            data = png(out);
            type = "image/png";
            if (data.length > MAX_STORED_BYTES) {
                data = jpeg(flatten(out), 0.88f);
                type = "image/jpeg";
            }
        } else {
            data = jpeg(flatten(out), 0.86f);
            type = "image/jpeg";
        }
        if (data.length > MAX_STORED_BYTES) {
            data = jpeg(flatten(out), 0.7f);
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into media_image (id, content_type, data, byte_size, width, height, created_by)
                values (:id, :type, :data, :size, :w, :h, :by)
                """).param("id", id).param("type", type).param("data", data).param("size", data.length)
                .param("w", out.getWidth()).param("h", out.getHeight()).param("by", actor).update();
        return id;
    }

    @Transactional
    public void delete(UUID id) {
        if (id != null) {
            jdbc.sql("delete from media_image where id = :id").param("id", id).update();
        }
    }

    @Transactional(readOnly = true)
    public Optional<Image> load(UUID id) {
        return jdbc.sql("select content_type, data from media_image where id = :id").param("id", id)
                .query((rs, i) -> new Image(rs.getString(1), rs.getBytes(2))).optional();
    }

    // ---------------- Internos ----------------

    private static String sniff(byte[] b) {
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "jpeg";
        }
        return null;
    }

    /** Lee primero el tamano declarado para rechazar "bombas" de descompresion antes de decodificar. */
    private static BufferedImage decode(byte[] upload, String format) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
            if (in == null || !readers.hasNext()) {
                throw invalid("UNSUPPORTED_IMAGE", "Usa una imagen PNG o JPG.");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 16 || h < 16) {
                    throw invalid("IMAGE_TOO_SMALL", "La imagen es demasiado pequena (minimo 16 px).");
                }
                if (w > MAX_SOURCE_SIDE || h > MAX_SOURCE_SIDE) {
                    throw invalid("IMAGE_TOO_LARGE", "La imagen supera 8000 px por lado.");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw invalid("UNSUPPORTED_IMAGE", "No pudimos leer la imagen. Usa un PNG o JPG.");
        }
    }

    private static BufferedImage squareCrop(BufferedImage src) {
        int side = Math.min(src.getWidth(), src.getHeight());
        int x = (src.getWidth() - side) / 2;
        // En retratos el rostro suele estar arriba: recorte desplazado hacia la parte superior.
        int y = (src.getHeight() - side) / 4;
        return src.getSubimage(x, y, side, side);
    }

    /** Reduce por pasos (mitades) para una buena calidad sin librerias externas. */
    private static BufferedImage fit(BufferedImage src, int max) {
        int type = src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        int w = src.getWidth();
        int h = src.getHeight();
        double scale = Math.min(1.0, (double) max / Math.max(w, h));
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));
        BufferedImage cur = redraw(src, w, h, type);
        while (w / 2 >= tw && h / 2 >= th) {
            w /= 2;
            h /= 2;
            cur = redraw(cur, w, h, type);
        }
        return w == tw && h == th ? cur : redraw(cur, tw, th, type);
    }

    private static BufferedImage redraw(BufferedImage src, int w, int h, int type) {
        BufferedImage dst = new BufferedImage(w, h, type);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static BufferedImage flatten(BufferedImage src) {
        if (!src.getColorModel().hasAlpha() && src.getType() == BufferedImage.TYPE_INT_RGB) {
            return src;
        }
        BufferedImage dst = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, src.getWidth(), src.getHeight());
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static byte[] png(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo codificar PNG", e);
        }
    }

    private static byte[] jpeg(BufferedImage img, float quality) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(img, null, null), param);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo codificar JPEG", e);
        } finally {
            writer.dispose();
        }
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }
}
