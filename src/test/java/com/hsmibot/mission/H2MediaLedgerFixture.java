package com.hsmibot.mission;

import org.springframework.jdbc.core.JdbcTemplate;
import com.hsmibot.media.service.MediaUploadReadiness;

/** H2-only ledger fixture for Mission tests that exercise multipart uploads. */
final class H2MediaLedgerFixture {
 static void prepare(JdbcTemplate jdbc, MediaUploadReadiness readiness) {
  Boolean h2=jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection ->
      connection.getMetaData().getDatabaseProductName().equals("H2"));
  if (!Boolean.TRUE.equals(h2)) return;
  jdbc.execute("""
   create table if not exists media_storage_operation(
    operation_id uuid primary key,media_id bigint not null references media(media_id),generation bigint not null,
    attempt_token uuid not null unique,operation_type varchar(6) not null,object_key varchar(512) not null,
    staging_token uuid unique,status varchar(32) not null,accounting_status varchar(7) not null default 'PENDING',
    expected_size bigint,expected_sha256 varchar(64),content_type varchar(128),device_id bigint,inode bigint,
    mount_identity varchar(256),journal_generation bigint,journal_sequence bigint,receipt_sha256 varchar(64),
    created_at timestamp not null,updated_at timestamp not null,completed_at timestamp,accounting_applied_at timestamp,
    unique(media_id,generation))
   """);
  jdbc.execute("alter table media_storage_operation add column if not exists device_id bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists inode bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists mount_identity varchar(256)");
  jdbc.execute("alter table media_storage_operation add column if not exists journal_generation bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists journal_sequence bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists receipt_sha256 varchar(64)");
  jdbc.execute("alter table media_storage_operation alter column accounting_status set default 'PENDING'");
  jdbc.execute("""
    create table if not exists media_quota_account(
    account_id varchar(64) primary key,max_bytes bigint not null,published_bytes bigint not null,
    reserved_bytes bigint not null,updated_at timestamp not null)
   """);
  jdbc.execute("""
   create table if not exists media_quota_reservation(
    operation_id uuid primary key references media_storage_operation(operation_id),
    account_id varchar(64) not null references media_quota_account(account_id),
    spool_bytes bigint not null,staging_bytes bigint not null,status varchar(8) not null,
    created_at timestamp not null,updated_at timestamp not null)
   """);
  jdbc.execute("""
   create table if not exists media_upload_intent(
    media_id bigint primary key references media(media_id),object_key varchar(512) not null,
    staging_token varchar(36) not null,content_type varchar(128),size_bytes bigint,sha256 varchar(64),
    status varchar(16) not null,created_at timestamp not null,updated_at timestamp not null)
   """);
  if (jdbc.queryForObject("select count(*) from media_quota_account where account_id='vps'", Integer.class)==0)
   jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('vps',5368709120,0,0,current_timestamp)");
  readiness.markReady();
 }
}
