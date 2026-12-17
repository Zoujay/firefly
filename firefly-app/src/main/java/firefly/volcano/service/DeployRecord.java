package firefly.volcano.service;

import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;

/** 某一时刻读到的部署记录，以及它对应的 Job 配置。 */
public record DeployRecord(VolcanoDeployBuildEntity build, VolcanoDeployConfigEntity config) {

}
