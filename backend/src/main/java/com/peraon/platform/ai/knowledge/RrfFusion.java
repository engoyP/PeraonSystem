package com.peraon.platform.ai.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RrfFusion {
    public static final int DEFAULT_K = 60;

    private RrfFusion() {}

    public record RankedItem<T>(long id, T payload, double score) {}

    public static <T> List<RankedItem<T>> fuse(List<List<RankedItem<T>>> rankedLists, int topK) {
        return fuse(rankedLists, DEFAULT_K, topK);
    }

    public static <T> List<RankedItem<T>> fuse(List<List<RankedItem<T>>> rankedLists, int k, int topK) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        Map<Long, T> payloads = new LinkedHashMap<>();
        for (List<RankedItem<T>> list : rankedLists) {
            if (list == null) continue;
            for (int rank = 0; rank < list.size(); rank++) {
                RankedItem<T> item = list.get(rank);
                double contribution = 1.0 / (k + rank + 1);
                scores.merge(item.id(), contribution, Double::sum);
                payloads.putIfAbsent(item.id(), item.payload());
            }
        }
        List<RankedItem<T>> merged = new ArrayList<>(scores.size());
        for (Map.Entry<Long, Double> e : scores.entrySet()) {
            merged.add(new RankedItem<>(e.getKey(), payloads.get(e.getKey()), e.getValue()));
        }
        merged.sort(Comparator.comparingDouble(RankedItem<T>::score).reversed());
        return merged.size() <= topK ? merged : merged.subList(0, topK);
    }
}
