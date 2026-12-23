package com.scenicface.gate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Application-level paths. Relative paths resolve against the process working directory. */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String modelsDir = "./models";
    private String stateFile = "./data/state.json";

    public String getModelsDir() {
        return modelsDir;
    }

    public void setModelsDir(String modelsDir) {
        this.modelsDir = modelsDir;
    }

    public String getStateFile() {
        return stateFile;
    }

    public void setStateFile(String stateFile) {
        this.stateFile = stateFile;
    }
}
