package dev.stevanoac.builder.command;

import dev.stevanoac.builder.design.Blueprint;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OutlineTest {

    @Test
    void beamsRunAlongAllTwelveEdges() {
        List<Outline.Beam> beams = Outline.beams(new Blueprint.Bounds(-2, 0, 3, 6, 15, 13));
        assertEquals(12, new HashSet<>(beams).size());

        Vector3f low = new Vector3f(Float.MAX_VALUE), high = new Vector3f(-Float.MAX_VALUE);
        for (Outline.Beam beam : beams) {
            low.min(beam.from());
            high.max(new Vector3f(beam.from()).add(beam.size()));
        }
        // The tallest side is 16, so beams are 0.16 thick and stick out half of that.
        assertEquals(0, low.distance(-2.08f, -0.08f, 2.92f), 0.001);
        assertEquals(0, high.distance(7.08f, 16.08f, 14.08f), 0.001);
    }
}
