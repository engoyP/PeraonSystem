package com.peraon.platform.ai.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class KnowledgeChunkAndRrfTest {

    @Test
    void headingAwareChunkingAndOverlap() {
        StringBuilder doc = new StringBuilder();
        doc.append("# 工艺作业指导书\n");
        doc.append("## 1. 准备工作\n");
        doc.append("检查设备气压与模具温度是否达标。\n");
        doc.append("## 2. 详细步骤\n");
        doc.append("步骤说明：保持压力稳定在标准区间。".repeat(80));

        List<TextChunker.Chunk> chunks = TextChunker.chunk(doc.toString(), 1, 800, 100);
        assertTrue(chunks.size() >= 3);
        assertEquals("工艺作业指导书 > 1. 准备工作", chunks.get(0).headingPath());
        assertEquals(1, chunks.get(0).pageNo());
        assertEquals("工艺作业指导书 > 2. 详细步骤", chunks.get(1).headingPath());
        assertTrue(chunks.get(1).content().length() <= 800);
    }

    @Test
    void rrfFusionBoostsItemsPresentInBothLists() {
        var vecList = List.of(
            new RrfFusion.RankedItem<>(10L, "doc-10", 0.95),
            new RrfFusion.RankedItem<>(20L, "doc-20", 0.90),
            new RrfFusion.RankedItem<>(30L, "doc-30", 0.85)
        );
        var kwList = List.of(
            new RrfFusion.RankedItem<>(20L, "doc-20", 5.0),
            new RrfFusion.RankedItem<>(40L, "doc-40", 3.0)
        );

        List<RrfFusion.RankedItem<String>> fused = RrfFusion.fuse(List.of(vecList, kwList), 3);
        assertEquals(3, fused.size());
        assertEquals(20L, fused.get(0).id()); // Ranked in both lists -> highest RRF score
    }
}
