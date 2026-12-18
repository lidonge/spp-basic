package com.servpp.lang.models.app;

import java.util.HashMap;
import java.util.Map;

/**
 * @author lidong@date 2023-11-29@version 1.0
 */
public class AnnotationDefine {
    private String name;
    private Map<String,String> parameters = new HashMap<>();
    /** The APP annotation block that declares this annotation; null for a line annotation. */
    private AppAnnotation block;

    public AnnotationDefine(String name) {
        this.name = name;
    }

    public Map<String, String> getParameters() {
        return parameters;
    }

    public void addParameter(String name, String value) {
        parameters.put(name,value);
    }

    public AppAnnotation getBlock() {
        return block;
    }

    void setBlock(AppAnnotation block) {
        this.block = block;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
