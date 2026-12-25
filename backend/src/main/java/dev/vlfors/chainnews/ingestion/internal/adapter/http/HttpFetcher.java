package dev.vlfors.chainnews.ingestion.internal.adapter.http;

import java.net.URI;

public interface HttpFetcher {

    FetchedResource get(URI uri);
}
