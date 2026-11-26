-- @kg-header-begin
-- ---- 迁移头部标准片段（原样复制自 sql/kangaroo/_snippets/header.sql，勿手改）----
-- 用 mysql 客户端跑脚本时会话时区是 SYSTEM；钉到 +08:00，now() 写进审计列才和应用写的对得上
set time_zone = '+08:00';

drop procedure if exists kg_assert_env;
drop procedure if exists kg_assert_same_collation;
drop procedure if exists kg_add_col_if_absent;
drop procedure if exists kg_add_idx_if_absent;
drop procedure if exists kg_drop_col_if_present;
drop procedure if exists kg_drop_idx_if_present;

delimiter $$

-- 库默认字符集必须是 utf8mb4；p_requires 列出的前置迁移版本（逗号分隔）必须都已记在账本里
create procedure kg_assert_env(in p_requires varchar(255))
begin
    declare v_left varchar(255) default trim(ifnull(p_requires, ''));
    declare v_ver varchar(16);
    declare v_pos int;
    declare v_msg varchar(255);
    if @@character_set_database <> 'utf8mb4' then
        signal sqlstate '45000' set message_text = '[kg_assert_env] 库默认字符集不是 utf8mb4，已中止';
    end if;
    if v_left <> '' and not exists (select 1 from information_schema.tables
                                    where table_schema = database() and table_name = 'kg_schema_version') then
        signal sqlstate '45000' set message_text = '[kg_assert_env] 没有迁移账本 kg_schema_version（V6 未执行），已中止';
    end if;
    while v_left <> '' do
        set v_pos = locate(',', v_left);
        if v_pos = 0 then
            set v_ver = v_left;
            set v_left = '';
        else
            set v_ver = trim(substring(v_left, 1, v_pos - 1));
            set v_left = trim(substring(v_left, v_pos + 1));
        end if;
        if v_ver <> '' and not exists (select 1 from kg_schema_version where version = cast(v_ver as unsigned)) then
            set v_msg = concat('[kg_assert_env] 前置迁移 V', v_ver, ' 未执行（账本里没有），已中止');
            signal sqlstate '45000' set message_text = v_msg;
        end if;
    end while;
end$$

-- 新表的排序规则必须与 kg_application 相同，否则 join 时报 Illegal mix of collations
create procedure kg_assert_same_collation(in p_table varchar(64))
begin
    declare v_ref varchar(64);
    declare v_got varchar(64);
    declare v_msg varchar(255);
    set v_ref = (select table_collation from information_schema.tables
                  where table_schema = database() and table_name = 'kg_application');
    set v_got = (select table_collation from information_schema.tables
                  where table_schema = database() and table_name = p_table);
    if v_got is null or v_ref is null or v_got <> v_ref then
        -- SIGNAL 的 message_text 上限 128 个字符，这里控制在 100 以内
        set v_msg = left(concat('[kg_assert_same_collation] ', p_table, ' 排序规则 ', ifnull(v_got, '(无此表)'),
                                ' ≠ kg_application 的 ', ifnull(v_ref, '(无此表)')), 120);
        signal sqlstate '45000' set message_text = v_msg;
    end if;
end$$

create procedure kg_add_col_if_absent(in p_table varchar(64), in p_column varchar(64), in p_ddl varchar(1024))
begin
    if not exists (select 1 from information_schema.columns
                   where table_schema = database() and table_name = p_table and column_name = p_column) then
        set @kg_s = concat('alter table ', p_table, ' add column ', p_ddl);
        prepare kg_st from @kg_s; execute kg_st; deallocate prepare kg_st;
    end if;
end$$

create procedure kg_add_idx_if_absent(in p_table varchar(64), in p_index varchar(64), in p_ddl varchar(1024))
begin
    if not exists (select 1 from information_schema.statistics
                   where table_schema = database() and table_name = p_table and index_name = p_index) then
        set @kg_s = concat('alter table ', p_table, ' add ', p_ddl);
        prepare kg_st from @kg_s; execute kg_st; deallocate prepare kg_st;
    end if;
end$$

create procedure kg_drop_col_if_present(in p_table varchar(64), in p_column varchar(64))
begin
    if exists (select 1 from information_schema.columns
               where table_schema = database() and table_name = p_table and column_name = p_column) then
        set @kg_s = concat('alter table ', p_table, ' drop column ', p_column);
        prepare kg_st from @kg_s; execute kg_st; deallocate prepare kg_st;
    end if;
end$$

create procedure kg_drop_idx_if_present(in p_table varchar(64), in p_index varchar(64))
begin
    if exists (select 1 from information_schema.statistics
               where table_schema = database() and table_name = p_table and index_name = p_index) then
        set @kg_s = concat('alter table ', p_table, ' drop index ', p_index);
        prepare kg_st from @kg_s; execute kg_st; deallocate prepare kg_st;
    end if;
end$$

delimiter ;
-- ---- 迁移头部标准片段结束 ----
-- @kg-header-end
-- 只要求 V133：本脚本中途断开后（V134 账本已删）可以直接重跑，接着撤回。
call kg_assert_env('133');
drop procedure if exists kg_round2_rollback;
delimiter $$
create procedure kg_round2_rollback()
begin
    if exists(select 1 from kg_ops_daily group by owner_id,city_id,role_code,biz_date having count(*)>1)
        or exists(select 1 from kg_insurance_refund where amount=0) then
        signal sqlstate '45000' set message_text='请先保全旧结构无法保存的日报或零元退费';
    end if;
    -- 签收表可能已在上一次中断的撤回里删掉：有表才查
    if exists(select 1 from information_schema.tables where table_schema=database() and table_name='kg_resume_forward_recipient') then
        if exists(select 1 from kg_resume_forward_recipient r join kg_resume_forward live on live.forward_id=r.forward_id where not exists (
            select 1 from kg_message m join kg_resume_forward f on f.forward_id=r.forward_id
            where m.biz_id=f.forward_id and m.biz_type='resume_forward' and m.mode='staff'
              and m.recipient_id=r.recipient_id and find_in_set(cast(m.msg_id as char) collate utf8mb4_unicode_ci,f.msg_ids)>0)) then
            signal sqlstate '45000' set message_text='请先保全旧结构无法保存的简历签收记录';
        end if;
    end if;
    -- 先删 V134 账本：撤回一开始新版后端就不能再启动，不会出现「账本是新的、结构是旧的」还放行的情况。
    delete from kg_schema_version where version=134;
    -- 删新规则和建旧规则放在同一条 ALTER 里，中途断开也不会出现没有约束的时候。
    if not exists(select 1 from information_schema.check_constraints where constraint_schema=database() and constraint_name='ck_ins_refund_amount' and check_clause not like '%verified_departure_date%') then
        if exists(select 1 from information_schema.table_constraints where constraint_schema=database() and table_name='kg_insurance_refund' and constraint_name='ck_ins_refund_amount') then
            alter table kg_insurance_refund drop check ck_ins_refund_amount, add constraint ck_ins_refund_amount check(amount>0 and (approved_amount is null or (approved_amount>0 and approved_amount<=amount)));
        else
            alter table kg_insurance_refund add constraint ck_ins_refund_amount check(amount>0 and (approved_amount is null or (approved_amount>0 and approved_amount<=amount)));
        end if;
    end if;
    if exists(select 1 from information_schema.table_constraints where constraint_schema=database() and table_name='kg_insurance_refund' and constraint_name='ck_ins_refund_departure_amount') then
        alter table kg_insurance_refund drop check ck_ins_refund_departure_amount;
    end if;
    if exists(select 1 from information_schema.statistics where table_schema=database() and table_name='kg_ops_daily' and index_name='uk_ops_daily' and column_name='stand_in') then
        alter table kg_ops_daily drop index uk_ops_daily, add unique key uk_ops_daily(owner_id,city_id,role_code,biz_date);
    end if;
end$$
delimiter ;
call kg_round2_rollback();
drop procedure kg_round2_rollback;
call kg_drop_col_if_present('kg_ops_daily','stand_in');
drop table if exists kg_resume_forward_recipient;
-- @kg-footer-begin
-- ---- 迁移尾部标准片段（原样复制自 sql/kangaroo/_snippets/header.sql，勿手改）----
drop procedure if exists kg_assert_env;
drop procedure if exists kg_assert_same_collation;
drop procedure if exists kg_add_col_if_absent;
drop procedure if exists kg_add_idx_if_absent;
drop procedure if exists kg_drop_col_if_present;
drop procedure if exists kg_drop_idx_if_present;
-- ---- 迁移尾部标准片段结束 ----
-- @kg-footer-end
delete from kg_schema_version where version=134;
