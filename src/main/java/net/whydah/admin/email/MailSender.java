package net.whydah.admin.email;

import net.whydah.sso.application.types.ApplicationCredential;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

import javax.mail.*;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.util.Properties;


public class MailSender implements IMailSender {
	private static final Logger log = LoggerFactory.getLogger(MailSender.class);

	private String smtpUsername;
	private String smtpPassword;
	private String smtpHost;
	private String smtpPort;
	private String smtpFromPersonalname;
	private String smtpFromAddress;

	
	public MailSender(String smtpUsername,
			String smtpPassword,
			String smtpHost,
			String smtpPort,
			String smtpFromPersonalname,
			String smtpFromAddress) {

		this.smtpUsername = smtpUsername;
		this.smtpPassword = smtpPassword;
		this.smtpHost = smtpHost;
		this.smtpPort = smtpPort;
		this.smtpFromPersonalname = smtpFromPersonalname;
		this.smtpFromAddress = smtpFromAddress;

		// Never log the SMTP password or username: say only whether they are set.
		log.info("email.smtp.host:{} port:{} username set:{} password set:{} from:{}",
				smtpHost, smtpPort, isSet(smtpUsername), isSet(smtpPassword), LogMask.address(smtpFromAddress));

	}

	private static boolean isSet(String value) {
		return value != null && !value.isBlank();
	}

	public void send(String recipients, String subject, String body) {
		log.debug("Sending email, subject={}", subject); // the body can hold a reset link
		log.info("If you are looking at the previous log statement and no mail get sent: try https://accounts.google.com/DisplayUnlockCaptcha");

		Properties smtpProperties = new Properties();

		smtpProperties.put("mail.smtp.host", smtpHost);
		smtpProperties.put("mail.smtp.socketFactory.port", smtpPort);
		smtpProperties.put("mail.smtp.socketFactory.class", "javax.net.ssl.SSLSocketFactory");
		smtpProperties.put("mail.smtp.auth", "true");
		smtpProperties.put("mail.smtp.port", smtpPort);
		// mail.debug prints the whole SMTP session, reset links included: off unless -Dmail.debug=true
		smtpProperties.put("mail.debug", System.getProperty("mail.debug", "false"));

		Session session = Session.getInstance(smtpProperties,
				new javax.mail.Authenticator() {
			protected PasswordAuthentication getPasswordAuthentication() {
				return new PasswordAuthentication(smtpUsername, smtpPassword);
			}
		});

		try {
			Message message = new MimeMessage(session);
			try {
				message.setFrom(new javax.mail.internet.InternetAddress(smtpFromAddress, smtpFromPersonalname));
			} catch (UnsupportedEncodingException e) {
				message.setFrom(new javax.mail.internet.InternetAddress(smtpFromAddress));
			}
			message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipients));
			message.setSubject(subject);
			message.setContent(body, "text/html; charset=utf-8");
			Transport.send(message);
			log.info("Sent email to {}", LogMask.recipients(recipients));
		} catch (MessagingException e) {
			String smtpInfo = "Error sending email. SMTP_HOST=" + smtpHost + ", SMTP_PORT=" + smtpPort + ", subject=" + subject;
			if (e.getCause() instanceof AuthenticationFailedException) {
				log.warn("Failed to send mail due to missconfiguration? Reason {}", e.getCause().getMessage());
			}
			throw new RuntimeException(smtpInfo, e);
		}
	}
}