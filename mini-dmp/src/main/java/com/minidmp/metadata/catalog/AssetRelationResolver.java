package com.minidmp.metadata.catalog;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 跨资产类型关联发现解析器（表 <-> 语义模型 <-> 指标 <-> API <-> 看板/报表）。
 */
@Component
public class AssetRelationResolver {

    public Map<String, Object> resolveRelations(String urn, List<Map<String, Object>> allAssets) {
        String cleanUrn = str(urn);
        Map<String, Object> target = null;
        for (Map<String, Object> item : allAssets) {
            if (cleanUrn.equals(str(item.get("urn")))) {
                target = item;
                break;
            }
        }
        if (target == null) {
            return Map.of("urn", cleanUrn, "related", List.of());
        }

        String type = str(target.get("assetType"));
        List<Map<String, Object>> related = switch (type) {
            case "TABLE" -> resolveForTable(target, allAssets);
            case "MODEL" -> resolveForModel(target, allAssets);
            case "METRIC" -> resolveForMetric(target, allAssets);
            case "API" -> resolveForApi(target, allAssets);
            default -> resolveByDomain(cleanUrn, target, allAssets);
        };
        return Map.of("urn", cleanUrn, "asset", target, "related", related);
    }

    private List<Map<String, Object>> resolveForTable(Map<String, Object> target, List<Map<String, Object>> all) {
        String refId = str(target.get("refId"));
        Map<String, Object> meta = asMap(target.get("meta"));
        List<Map<String, Object>> related = new ArrayList<>();
        List<String> linkedModels = new ArrayList<>();

        for (Map<String, Object> item : all) {
            if ("MODEL".equals(item.get("assetType"))) {
                Map<String, Object> im = asMap(item.get("meta"));
                if (refId.equals(str(im.get("primaryTableId")))) {
                    related.add(withRelation(item, "基于此表构建语义模型"));
                    linkedModels.add(str(item.get("code")));
                }
            }
        }
        for (Map<String, Object> item : all) {
            if ("METRIC".equals(item.get("assetType"))) {
                Map<String, Object> im = asMap(item.get("meta"));
                if (linkedModels.contains(str(im.get("modelCode")))) {
                    related.add(withRelation(item, "派生语义指标"));
                }
            } else if ("API".equals(item.get("assetType"))) {
                Map<String, Object> im = asMap(item.get("meta"));
                String mc = str(im.get("modelCode"));
                String sql = str(im.get("sqlTemplate"));
                String tblName = str(meta.get("tableName"));
                if ((!mc.isBlank() && linkedModels.contains(mc))
                        || (!tblName.isBlank() && sql.toLowerCase(Locale.ROOT).contains(tblName.toLowerCase(Locale.ROOT)))) {
                    related.add(withRelation(item, "对外开放数据 API"));
                }
            }
        }
        return related;
    }

    private List<Map<String, Object>> resolveForModel(Map<String, Object> target, List<Map<String, Object>> all) {
        String code = str(target.get("code"));
        String primaryTableId = str(asMap(target.get("meta")).get("primaryTableId"));
        List<Map<String, Object>> related = new ArrayList<>();
        for (Map<String, Object> item : all) {
            if ("TABLE".equals(item.get("assetType")) && primaryTableId.equals(str(item.get("refId")))) {
                related.add(withRelation(item, "主事实/宽表来源"));
            } else if ("METRIC".equals(item.get("assetType")) && code.equals(str(asMap(item.get("meta")).get("modelCode")))) {
                related.add(withRelation(item, "模型下属指标"));
            } else if ("API".equals(item.get("assetType")) && code.equals(str(asMap(item.get("meta")).get("modelCode")))) {
                related.add(withRelation(item, "基于模型发布的 API"));
            }
        }
        return related;
    }

    private List<Map<String, Object>> resolveForMetric(Map<String, Object> target, List<Map<String, Object>> all) {
        String modelCode = str(asMap(target.get("meta")).get("modelCode"));
        List<Map<String, Object>> related = new ArrayList<>();
        for (Map<String, Object> item : all) {
            if ("MODEL".equals(item.get("assetType")) && modelCode.equals(str(item.get("code")))) {
                related.add(withRelation(item, "所属语义模型"));
            } else if ("API".equals(item.get("assetType")) && modelCode.equals(str(asMap(item.get("meta")).get("modelCode")))) {
                related.add(withRelation(item, "开放服务接口"));
            }
        }
        return related;
    }

    private List<Map<String, Object>> resolveForApi(Map<String, Object> target, List<Map<String, Object>> all) {
        String modelCode = str(asMap(target.get("meta")).get("modelCode"));
        List<Map<String, Object>> related = new ArrayList<>();
        if (modelCode.isBlank()) return related;
        for (Map<String, Object> item : all) {
            if ("MODEL".equals(item.get("assetType")) && modelCode.equals(str(item.get("code")))) {
                related.add(withRelation(item, "依赖语义模型"));
            } else if ("METRIC".equals(item.get("assetType")) && modelCode.equals(str(asMap(item.get("meta")).get("modelCode")))) {
                related.add(withRelation(item, "输出指标口径"));
            }
        }
        return related;
    }

    private List<Map<String, Object>> resolveByDomain(String cleanUrn, Map<String, Object> target, List<Map<String, Object>> all) {
        String dom = str(target.get("domain")).toLowerCase(Locale.ROOT);
        List<Map<String, Object>> related = new ArrayList<>();
        for (Map<String, Object> item : all) {
            if (cleanUrn.equals(str(item.get("urn")))) continue;
            if (!dom.isBlank() && dom.equals(str(item.get("domain")).toLowerCase(Locale.ROOT))) {
                related.add(withRelation(item, "同业务域关联资产"));
                if (related.size() >= 8) break;
            }
        }
        return related;
    }

    private Map<String, Object> withRelation(Map<String, Object> item, String relationLabel) {
        Map<String, Object> copy = new LinkedHashMap<>(item);
        copy.put("relationLabel", relationLabel);
        return copy;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
