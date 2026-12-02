package io.github.qmjy.mapserver.service;

import org.locationtech.jts.geom.Envelope;

public interface TileSplitService {


    Envelope calculateTileEnvelope(int tileX, int tileY, int zoom);
}
