package com.hsmibot.push.service;

import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.push.api.WebPushDtos.*;
import com.hsmibot.push.entity.*;
import com.hsmibot.push.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Service
public class WebPushService {
 private final WebPushSubscriptionRepository subscriptions; private final PushDeliveryRepository deliveries; private final AccountRepository accounts;
 public WebPushService(WebPushSubscriptionRepository s,PushDeliveryRepository d,AccountRepository a){subscriptions=s;deliveries=d;accounts=a;}
 @Transactional public SubscriptionResponse upsert(Long accountId,SubscriptionRequest req){
  var s=subscriptions.findByEndpoint(req.endpoint()).orElseGet(WebPushSubscription::new); if(s.getAccount()==null)s.setAccount(accounts.findById(accountId).orElseThrow());
  if(!s.getAccount().getAccountId().equals(accountId)) throw new IllegalArgumentException("Subscription endpoint belongs to another account");
  s.setEndpoint(req.endpoint());s.setP256dhKey(req.p256dh());s.setAuthKey(req.auth());s.setEnabled(true);s.setLastSeenAt(LocalDateTime.now());if(s.getCreatedAt()==null)s.setCreatedAt(LocalDateTime.now());s=subscriptions.save(s);return new SubscriptionResponse(s.getSubscriptionId(),s.getEndpoint(),s.isEnabled());
 }
 @Transactional public void remove(Long accountId,String endpoint){subscriptions.findByEndpoint(endpoint).filter(s->s.getAccount().getAccountId().equals(accountId)).ifPresent(s->{s.setEnabled(false);subscriptions.save(s);});}
 @Transactional public long enqueue(AlertRecipient recipient){var account=recipient.getHouseMember().getAccount();if(account==null)return 0;long n=0;for(var s:subscriptions.findByAccountAccountIdAndEnabledTrue(account.getAccountId())){String key="alert-recipient:"+recipient.getAlertRecipientId()+":subscription:"+s.getSubscriptionId();if(deliveries.findByDedupeKey(key).isPresent())continue;var d=new PushDelivery();d.setAlertRecipient(recipient);d.setSubscription(s);d.setDedupeKey(key);d.setPayload(payload(recipient));d.setStatus("PENDING");d.setNextAttemptAt(LocalDateTime.now());d.setCreatedAt(LocalDateTime.now());deliveries.save(d);n++;}return n;}
 private String payload(AlertRecipient r){var a=r.getAlert();return "{\"alertId\":"+a.getAlertId()+",\"title\":\""+json(a.getTitle())+"\",\"message\":\""+json(a.getMessage())+"\"}";}
 private static String json(String s){return s==null?"":s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n");}
}
