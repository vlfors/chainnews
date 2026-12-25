package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import java.net.URI;
import java.util.List;

interface GoogleNewsUrlResolver {

    List<GoogleNewsUrlResolution> resolveAll(List<URI> googleNewsUrls, String language, String country);
}
