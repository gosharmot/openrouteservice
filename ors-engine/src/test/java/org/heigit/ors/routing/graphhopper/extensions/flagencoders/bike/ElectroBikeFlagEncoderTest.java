/*  This file is part of Openrouteservice.
 *
 *  Openrouteservice is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version 2.1
 *  of the License, or (at your option) any later version.

 *  This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.

 *  You should have received a copy of the GNU Lesser General Public License along with this library;
 *  if not, see <https://www.gnu.org/licenses/>.
 */
package org.heigit.ors.routing.graphhopper.extensions.flagencoders.bike;

import com.graphhopper.reader.ReaderNode;
import com.graphhopper.reader.ReaderWay;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.storage.IntsRef;
import com.graphhopper.util.PMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ElectroBikeFlagEncoderTest {
    private static final String PROFILE = """
            {
              "mean_speed": 16, "downhill_max_speed": 28,
              "prefer_highway": ["cycleway"], "avoid_highway": ["service"],
              "block_by_default_barriers": ["lift_gate"], "pushing_sections": ["path"],
              "highway": {"residential": 17, "steps": 3, "path": 7, "cycleway": 19},
              "surface": {"asphalt": 13}, "tracktype": {"grade1": 15}
            }
            """;

    @TempDir
    Path directory;

    private ElectroBikeFlagEncoder encoder(String json) throws IOException {
        Path file = Files.writeString(directory.resolve("profile.json"), json);
        return new ElectroBikeFlagEncoder(new PMap(), file.toString());
    }

    private static ReaderWay way(String type) {
        ReaderWay way = new ReaderWay(1);
        way.setTag("highway", type);
        return way;
    }

    @Test
    void missingFileCannotSilentlyUseDefaults() {
        String missing = directory.resolve("missing.json").toString();
        assertThrows(IllegalArgumentException.class, () -> new ElectroBikeFlagEncoder(new PMap(), missing));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "31", "2.5", "null", "\"7\"", "false"})
    void invalidSpeed(String value) {
        assertThrows(IllegalArgumentException.class, () -> encoder(PROFILE.replace("17", value)));
    }

    @Test
    void invalidDocument() {
        for (String json : new String[]{"null", "{", "{}", PROFILE + "{}", PROFILE.replace("surface", "surfaces"),
                PROFILE.replace("\"path\"]", "\"\"]"), PROFILE.replace("\"path\"]", "null]"),
                PROFILE.replace("\"grade1\": 15", "\"grade1\": 15, \"grade1\": 17"),
                PROFILE.replace("\"surface\":", "\"surface\": null, \"other\":")}) {
            assertThrows(IllegalArgumentException.class, () -> encoder(json), json);
        }
    }

    @Test
    void preservesUpstreamBehaviorWithoutConfig() {
        ElectroBikeFlagEncoder encoder = new ElectroBikeFlagEncoder(new PMap(), null);
        assertEquals(20, encoder.getMeanSpeed());
        assertEquals(30, encoder.getDownhillMaxSpeed());
        assertEquals(21, encoder.getSpeed(way("residential")));
        assertEquals(2, encoder.getSpeed(way("steps")));
        assertTrue(encoder.getPropertiesString().contains("speed_factor=2.0|speed_bits=4"));
        assertFalse(encoder.getPropertiesString().contains("profile_sha256"));
    }

    @Test
    void loadsAllSettingsAndRetainsCommonRestrictions() throws IOException {
        ElectroBikeFlagEncoder encoder = encoder(PROFILE);
        assertEquals(16, encoder.getMeanSpeed());
        assertEquals(28, encoder.getDownhillMaxSpeed());
        assertEquals(17, encoder.getSpeed(way("residential")));
        assertEquals(3, encoder.getSpeed(way("steps")));
        ReaderWay road = way("residential");
        road.setTag("surface", "asphalt");
        assertEquals(13, encoder.getSpeed(road));
        ReaderWay track = way("track");
        track.setTag("tracktype", "grade1");
        assertEquals(15, encoder.getSpeed(track));
        assertTrue(encoder.preferHighwayTags.contains("cycleway"));
        assertFalse(encoder.preferHighwayTags.contains("service"));
        assertTrue(encoder.avoidHighwayTags.contains("service"));
        assertFalse(encoder.avoidHighwayTags.contains("primary"));
        assertTrue(encoder.avoidHighwayTags.contains("motorway"));
        assertTrue(encoder.isPushingSection(way("path")));
        assertFalse(encoder.isPushingSection(way("footway")));
        ReaderNode node = new ReaderNode(1, 0, 0);
        node.setTag("barrier", "lift_gate");
        assertTrue(encoder.isBarrier(node));
        node.setTag("barrier", "kissing_gate");
        assertFalse(encoder.isBarrier(node));
        node.setTag("barrier", "stile");
        assertTrue(encoder.isBarrier(node));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 9, 13, 15, 17, 18, 30})
    void roundTripsIntegerSpeedsThroughEdgeFlags(int speed) throws IOException {
        ElectroBikeFlagEncoder encoder = encoder(PROFILE.replace("17", Integer.toString(speed)));
        EncodingManager manager = EncodingManager.create(encoder);
        ReaderWay road = way("residential");
        IntsRef flags = encoder.handleWayTags(manager.createEdgeFlags(), road, encoder.getAccess(road));
        assertEquals(speed, encoder.getAverageSpeedEnc().getDecimal(false, flags));
        road.setTag("maxspeed", "5");
        flags = encoder.handleWayTags(manager.createEdgeFlags(), road, encoder.getAccess(road));
        assertEquals(Math.min(5, speed), encoder.getAverageSpeedEnc().getDecimal(false, flags));
    }

    @Test
    void graphPropertiesIdentifyTheProfile() throws IOException {
        String first = encoder(PROFILE).getPropertiesString();
        assertTrue(first.contains("speed_factor=1.0|speed_bits=5"));
        assertEquals(first, encoder(PROFILE).getPropertiesString());
        assertNotEquals(first, encoder(PROFILE.replace("17", "15")).getPropertiesString());
    }
}
