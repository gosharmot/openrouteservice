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

import com.google.common.hash.Hashing;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** The electric-bike overrides for one OSM import, in whole km/h. */
record ElectroBikeConfig(int meanSpeed, int downhillMaxSpeed, List<String> preferHighway,
                         List<String> avoidHighway, List<String> blockByDefaultBarriers,
                         List<String> pushingSections, Map<String, Integer> highway,
                         Map<String, Integer> surface, Map<String, Integer> tracktype) {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    record Loaded(ElectroBikeConfig profile, String sha256) {
    }

    static Loaded load(Path path) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            ElectroBikeConfig config = MAPPER.readValue(bytes, ElectroBikeConfig.class);
            if (config == null) {
                throw new IllegalArgumentException("Expected an electric-bike profile object in " + path);
            }
            return new Loaded(config, Hashing.sha256().hashBytes(bytes).toString());
        } catch (IOException | JacksonException ex) {
            throw new IllegalArgumentException("Cannot load electric-bike profile " + path + ": " + ex.getMessage(), ex);
        }
    }

    ElectroBikeConfig {
        checkSpeed("mean_speed", meanSpeed);
        checkSpeed("downhill_max_speed", downhillMaxSpeed);
        checkTags("prefer_highway", preferHighway);
        checkTags("avoid_highway", avoidHighway);
        checkTags("block_by_default_barriers", blockByDefaultBarriers);
        checkTags("pushing_sections", pushingSections);
        checkTable("highway", highway);
        checkTable("surface", surface);
        checkTable("tracktype", tracktype);
    }

    private static void checkTable(String name, Map<String, Integer> speeds) {
        checkTags(name, speeds.keySet());
        speeds.forEach((tag, speed) -> checkSpeed(name + "." + tag, speed));
    }

    private static void checkTags(String name, Iterable<String> tags) {
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                throw new IllegalArgumentException(name + " contains an empty tag");
            }
        }
    }

    private static void checkSpeed(String name, Integer speed) {
        // CommonBikeFlagEncoder caps non-elevation speeds at 30 km/h.
        if (speed == null || speed < 1 || speed > 30) {
            throw new IllegalArgumentException(name + " must be an integer from 1 to 30 km/h");
        }
    }
}
