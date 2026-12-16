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

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.util.PMap;
import org.heigit.ors.routing.graphhopper.extensions.flagencoders.FlagEncoderNames;

import java.nio.file.Path;

public class ElectroBikeFlagEncoder extends CommonBikeFlagEncoder {
    private final ElectroBikeConfig config;
    private final String configHash;

    public ElectroBikeFlagEncoder(PMap properties) {
        this(properties, System.getenv("ORS_ELECTROBIKE_CONFIG"));
    }

    ElectroBikeFlagEncoder(PMap properties, String path) {
        this((int) properties.getLong("speed_bits", 4) + (properties.getBool("consider_elevation", false) ? 1 : 0),
                properties.getLong("speed_factor", 2),
                properties.getBool("turn_costs", false) ? 1 : 0, properties.getBool("consider_elevation", false),
                path == null ? null : ElectroBikeConfig.load(Path.of(path)));
        setProperties(properties);
    }

    public ElectroBikeFlagEncoder(int speedBits, double speedFactor, int maxTurnCosts, boolean considerElevation) {
        this(speedBits, speedFactor, maxTurnCosts, considerElevation, null);
    }

    private ElectroBikeFlagEncoder(int speedBits, double speedFactor, int maxTurnCosts,
                                   boolean considerElevation, ElectroBikeConfig.Loaded loaded) {
        // Five bits cover the full 1..30 km/h range without rounding odd speeds.
        super(loaded == null ? speedBits : 5, loaded == null ? speedFactor : 1, maxTurnCosts, considerElevation);
        config = loaded == null ? null : loaded.profile();
        configHash = loaded == null ? null : loaded.sha256();
        setSpecificClassBicycle("touring");
        if (config == null) {
            applyDefaults();
        } else {
            config.highway().forEach(this::setHighwaySpeed);
            config.surface().forEach(this::setSurfaceSpeed);
            config.tracktype().forEach(this::setTrackTypeSpeed);
            preferHighwayTags.addAll(config.preferHighway());
            avoidHighwayTags.addAll(config.avoidHighway());
            blockByDefaultBarriers.addAll(config.blockByDefaultBarriers());
            config.pushingSections().forEach(this::addPushingSection);
            if (considerElevation) {
                maxPossibleSpeed = config.downhillMaxSpeed();
            }
        }
    }

    private void applyDefaults() {
        preferHighwayTags.add("service");
        preferHighwayTags.add("tertiary");
        preferHighwayTags.add("tertiary_link");
        preferHighwayTags.add("residential");
        preferHighwayTags.add("unclassified");

        setTrackTypeSpeed("grade1", 21); // paved
        setTrackTypeSpeed("grade2", 15); // now unpaved ...
        setTrackTypeSpeed("grade3", 9);
        setTrackTypeSpeed("grade4", 7);
        setTrackTypeSpeed("grade5", 4); // like sand/grass

        setSurfaceSpeed("paved", 21);
        setSurfaceSpeed("asphalt", 21);
        setSurfaceSpeed("cobblestone", 9);
        setSurfaceSpeed("cobblestone:flattened", 11);
        setSurfaceSpeed("sett", 11);
        setSurfaceSpeed("concrete", 21);
        setSurfaceSpeed("concrete:lanes", 18);
        setSurfaceSpeed("concrete:plates", 18);
        setSurfaceSpeed("paving_stones", 13);
        setSurfaceSpeed("paving_stones:30", 13);
        setSurfaceSpeed("unpaved", 15);
        setSurfaceSpeed("compacted", 17);
        setSurfaceSpeed("dirt", 11);
        setSurfaceSpeed("earth", 13);
        setSurfaceSpeed("fine_gravel", 19);
        setSurfaceSpeed("grass", 9);
        setSurfaceSpeed("grass_paver", 9);
        setSurfaceSpeed("gravel", 13);
        setSurfaceSpeed("ground", 13);
        setSurfaceSpeed("ice", PUSHING_SECTION_SPEED / 2);
        setSurfaceSpeed("metal", 11);
        setSurfaceSpeed("mud", 11);
        setSurfaceSpeed("pebblestone", 18);
        setSurfaceSpeed("salt", 7);
        setSurfaceSpeed("sand", 7);
        setSurfaceSpeed("wood", 7);

        setHighwaySpeed("living_street", 9);
        setHighwaySpeed("steps", PUSHING_SECTION_SPEED / 2);
        setHighwaySpeed("cycleway", 21);
        setHighwaySpeed("path", 13);
        setHighwaySpeed("footway", 7);
        setHighwaySpeed("pedestrian", 7);
        setHighwaySpeed("road", 14);
        setHighwaySpeed("track", 13);
        setHighwaySpeed("service", 15);
        setHighwaySpeed("unclassified", 18);
        setHighwaySpeed("residential", 21);

        setHighwaySpeed("trunk", 20);
        setHighwaySpeed("trunk_link", 20);
        setHighwaySpeed("primary", 21);
        setHighwaySpeed("primary_link", 21);
        setHighwaySpeed("secondary", 21);
        setHighwaySpeed("secondary_link", 21);
        setHighwaySpeed("tertiary", 21);
        setHighwaySpeed("tertiary_link", 21);

        addPushingSection("path");
        addPushingSection("footway");
        addPushingSection("pedestrian");
        addPushingSection("steps");

        avoidHighwayTags.add("trunk");
        avoidHighwayTags.add("trunk_link");
        avoidHighwayTags.add("primary");
        avoidHighwayTags.add("primary_link");
        avoidHighwayTags.add("secondary");
        avoidHighwayTags.add("secondary_link");

        blockByDefaultBarriers.add("kissing_gate");
    }

    @Override
    protected String getPropertiesString() {
        // GraphHopper compares these properties when reopening an existing graph.
        String properties = super.getPropertiesString();
        return configHash == null ? properties : properties + "|profile_sha256=" + configHash;
    }

    @Override
    int getSpeed(ReaderWay way) {
        // The common encoder handles stairs before consulting the speed tables.
        if (config != null && way.hasTag(KEY_HIGHWAY, KEY_STEPS)) {
            return config.highway().getOrDefault(KEY_STEPS, PUSHING_SECTION_SPEED / 2);
        }
        return super.getSpeed(way);
    }

    @Override
    public double getMeanSpeed() {
        return config == null ? 20 : config.meanSpeed();
    }

    @Override
    protected double getDownhillMaxSpeed() {
        return config == null ? 30 : config.downhillMaxSpeed();
    }

    @Override
    public String toString() {
        return FlagEncoderNames.BIKE_ELECTRO;
    }
}
