package com.servpp.service.runtime;

import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule.Condition;

public record RepositoryQueryKeyPlan(int argumentIndex,
                                     String argumentTypeName,
                                     String argumentPath,
                                     String repositoryPath,
                                     String repositoryPathRoot,
                                     String identitySource,
                                     String runtimeIdentityPath,
                                     String repositoryColumn,
                                     boolean crossAggregateKey,
                                     boolean appDdlColumnPushdown,
                                     Condition condition,
                                     boolean tuple) {
    public RepositoryQueryKeyPlan {
        if (condition == null) condition = Condition.EQ;
    }

    public RepositoryQueryKeyPlan(int argumentIndex, String argumentTypeName, String argumentPath,
                                  String repositoryPath, String repositoryPathRoot, String identitySource,
                                  String runtimeIdentityPath, String repositoryColumn, boolean crossAggregateKey,
                                  boolean appDdlColumnPushdown) {
        this(argumentIndex, argumentTypeName, argumentPath, repositoryPath, repositoryPathRoot, identitySource,
                runtimeIdentityPath, repositoryColumn, crossAggregateKey, appDdlColumnPushdown, Condition.EQ, false);
    }
}
