domain parties;
application partiesApp { environment testing { deploy parties; } }
scope { local { runReadOwner; runReadOwnerCode; runReadParent; runCheckOwner; runWriteOwner; runWriteParent; runGuardOwner; runGuardParent; runFirstChain; runLoopParent; runGuardedLoopParent; } }
web { expose runReadOwner; expose runReadOwnerCode; expose runReadParent; expose runCheckOwner; expose runWriteOwner; expose runWriteParent; expose runGuardOwner; expose runGuardParent; expose runFirstChain; expose runLoopParent; expose runGuardedLoopParent; }
