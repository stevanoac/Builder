package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.design.SavedObject;
import dev.stevanoac.builder.error.BuildException;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Folders of pictures and schematics whose style a build can follow. */
public final class ReferenceFolder {

    private static final String PICTURE = ".+\\.(png|jpe?g)", SCHEMATIC = ".+\\.schem(atic)?";
    private static final int MAX_FILES = 4, MAX_SIDE = 1024, MAX_SCHEMATIC_SIZE = 256;
    private static final long MAX_PICTURE_BYTES = 20_000_000, MAX_PIXELS = 50_000_000;

    private final File folder;

    public ReferenceFolder(File folder) {
        this.folder = folder;
    }

    /** Names of the folders in it, sorted; empty if there are none. */
    public List<String> names() {
        File[] folders = folder.listFiles(File::isDirectory);
        return folders == null ? List.of() : Arrays.stream(folders).map(File::getName).sorted().toList();
    }

    /** How many schematics, or else pictures, are in all folders together, without checking whether they can be used. */
    public long count(boolean schematics) {
        return names().stream().map(name -> new File(folder, name).listFiles(File::isFile)).filter(Objects::nonNull).flatMap(Arrays::stream)
                .map(file -> file.getName().toLowerCase(Locale.ROOT)).filter(name -> name.matches(schematics ? SCHEMATIC : PICTURE)).count();
    }

    /** Slow, so never call it on the main thread. Skipped files are explained to {@code problem}. */
    public List<DesignRequest.Reference> load(String name, ToIntFunction<String> colour, Consumer<String> problem)
            throws BuildException {
        // Only a listed name is turned into a path, so a typed name can't leave the folder.
        String found = names().stream().filter(name::equalsIgnoreCase).findFirst()
                .orElseThrow(() -> new BuildException("There is no reference folder called " + name + "."));
        List<File> files = new ArrayList<>();
        File[] all = new File(folder, found).listFiles(File::isFile);
        if (all != null) {
            Arrays.sort(all);
            for (File file : all) {
                String lower = file.getName().toLowerCase(Locale.ROOT);
                if (lower.matches(PICTURE) || lower.matches(SCHEMATIC)) {
                    files.add(file);
                } else if (lower.matches(".+\\.(webp|gif)")) {
                    problem.accept("Skipped reference " + file.getName() + ": save it as PNG or JPG.");
                }
            }
        }
        if (files.size() > MAX_FILES) {
            problem.accept("Only the first " + MAX_FILES + " references are used. There are " + files.size() + " in the folder.");
        }
        List<DesignRequest.Reference> references = new ArrayList<>();
        for (File file : files.subList(0, Math.min(files.size(), MAX_FILES))) {
            try {
                boolean schematic = file.getName().toLowerCase(Locale.ROOT).matches(SCHEMATIC);
                references.add(schematic ? schematic(file, colour) : picture(file));
            } catch (IOException | RuntimeException e) {
                problem.accept("Skipped reference " + file.getName() + ": " + e.getMessage());
            }
        }
        if (references.isEmpty()) {
            throw new BuildException("The folder " + found + " has no usable files. It takes PNG, JPG, .schem and .schematic.");
        }
        return references;
    }

    private static DesignRequest.Reference schematic(File file, ToIntFunction<String> colour) throws IOException {
        SavedObject object = ObjectFolder.read(file, MAX_SCHEMATIC_SIZE);

        return new DesignRequest.Reference("a Minecraft build drawn from its south-east and north-west corners, "
                + object.summary(), object.drawings(colour));
    }

    private static DesignRequest.Reference picture(File file) throws IOException {
        if (file.length() > MAX_PICTURE_BYTES) {
            throw new IOException("the file is larger than " + MAX_PICTURE_BYTES / 1_000_000 + " MB");
        }
        return new DesignRequest.Reference("a picture", List.of(png(decode(file))));
    }

    private static BufferedImage decode(File file) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
            ImageReader reader = ImageIO.getImageReaders(in).next();
            try {
                reader.setInput(in);
                // Checked before decoding: a small file can hold a picture too big for the server's memory.
                if ((long) reader.getWidth(0) * reader.getHeight(0) <= MAX_PIXELS) {
                    return reader.read(0);
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw new IOException("it isn't a readable picture", e);
        }
        throw new IOException("it has more than " + MAX_PIXELS / 1_000_000 + " million pixels");
    }

    /** Re-encoding drops metadata such as where a photo was taken, and a smaller picture uses less of the model limit. */
    private static byte[] png(BufferedImage image) throws IOException {
        double scale = Math.min(1, (double) MAX_SIDE / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        // Halving first, because one big bilinear step skips pixels.
        while (image.getWidth() >= 2 * width && image.getHeight() >= 2 * height) {
            image = drawn(image, image.getWidth() / 2, image.getHeight() / 2);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageIO.write(drawn(image, width, height), "png", out);
        }
        return bytes.toByteArray();
    }

    private static BufferedImage drawn(BufferedImage image, int width, int height) {
        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = copy.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        return copy;
    }
}
