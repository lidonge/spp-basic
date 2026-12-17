domain pool;
application poolApp { environment develop { deploy pool; transactions { mode: LOCAL; resource: poolResource; } } }
tables entities { table POOL(Pool) { primarykey(Pool.uid); } }
transactions { default at resource poolResource; }
play Main by pool.Pool { uid = uid; slot = slot; left = left; used = used; }
play Side by pool.Pool { uid = uid; slot = slot; left = left; used = used; }
scope { local { quantum resource(poolResource, Pool.left, Pool.used, Pool.level) burn; } }
play Gate by pool.Pool { uid = uid; slot = slot; level = level; }
